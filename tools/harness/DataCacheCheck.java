import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.Repository;
import cc.wecraft.octant.internal.data.SimpleDataService;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * data 缓存上限的离线校验。
 *
 * <p>不启动服务端：直接构造 {@code SimpleDataService}，用临时 SQLite 库验证
 * LRU 淘汰、写队列钉住、list() 不回填、墓碑清理与配置边界。门禁脚本
 * {@code tools/verify-data-cache.py} 负责编译并运行本类。</p>
 *
 * <p>输出协议：每条断言一行 {@code CHECK <name> <ok|fail> <detail>}，
 * 全部通过退出码 0，否则 1。</p>
 */
public final class DataCacheCheck {

    private static final Codec<String> STRING_CODEC = new Codec<>() {
        @Override
        public String encode(String value) {
            return value;
        }

        @Override
        public String decode(String payload) {
            return payload;
        }
    };

    private static int checks;
    private static int failures;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("octant-cache-check");
        try {
            boundedCase(root.resolve("bounded"));
            unboundedCase(root.resolve("unbounded"));
            negativeLimitCase(root.resolve("negative"));
            threadCheckCases(root.resolve("thread"));
        } finally {
            deleteTree(root);
        }
        System.out.println("SUMMARY checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void boundedCase(Path folder) throws Exception {
        SimpleDataService service = new SimpleDataService(
                Logger.getLogger("DataCacheCheck"), folder, new StubConfig(8));
        try {
            DataStore store = service.store(DataDomain.of("cachetest"));
            Repository<String, String> repository =
                    store.repository("records", String.class, STRING_CODEC);

            check("summary-limit", service.cacheSummary().startsWith("max=8"),
                    service.cacheSummary());

            for (int i = 0; i < 20; i++) {
                repository.save("k" + i, "v" + i);
            }
            store.flush();
            waitFor(() -> cached(repository) <= 8 && pending(repository) == 0, 5000);
            check("bounded-after-writes", cached(repository) <= 8,
                    "cached=" + cached(repository) + " pending=" + pending(repository));

            boolean readable = true;
            for (int i = 0; i < 20; i++) {
                Optional<String> value = repository.find("k" + i);
                if (value.isEmpty() || !("v" + i).equals(value.get())) {
                    readable = false;
                }
            }
            check("read-after-evict", readable, "20/20 values readable");

            // 写队列的完成顺序不固定，落盘后的缓存集合不是确定的 LRU 尾部；
            // 先用反射清空缓存，再按已知顺序读 k0..k7，得到确定的 [k0..k7]。
            store.flush();
            waitFor(() -> pending(repository) == 0, 5000);
            clearCache(repository);
            for (int i = 0; i < 8; i++) {
                repository.find("k" + i);
            }
            check("lru-baseline", cachedKeys(repository).equals(Set.of(
                    "k0", "k1", "k2", "k3", "k4", "k5", "k6", "k7")),
                    "cached=" + cachedKeys(repository));

            // 触碰 k0 后写入 k8：LRU 应淘汰 k1，而不是刚被访问的 k0。
            repository.find("k0");
            repository.save("k8", "v8");
            boolean keptRecent = cachedKeys(repository).contains("k0");
            boolean evictedLeastRecent = !cachedKeys(repository).contains("k1");
            check("lru-evicts-oldest", keptRecent && evictedLeastRecent,
                    "cached=" + cachedKeys(repository));

            int listed = repository.list().size();
            check("list-size", listed == 20, "size=" + listed);
            check("list-no-prefill", cached(repository) <= 8,
                    "cached=" + cached(repository));

            boolean deleted = repository.delete("k0");
            check("delete-removes-cache", deleted && !cachedKeys(repository).contains("k0"),
                    "deleted=" + deleted + " cached=" + cachedKeys(repository));
            check("delete-tombstone-blocks-read", repository.find("k0").isEmpty(),
                    "find=" + repository.find("k0"));

            store.flush();
            waitFor(() -> pending(repository) == 0 && tombstones(repository).isEmpty(), 5000);
            check("delete-tombstone-cleared", tombstones(repository).isEmpty(),
                    "tombstones=" + tombstones(repository));
            check("delete-after-flush", repository.find("k0").isEmpty(),
                    "find=" + repository.find("k0"));
            check("delete-list-size", repository.list().size() == 19,
                    "size=" + repository.list().size());
            check("summary-counts", service.cacheSummary().contains("cachetest/records="),
                    service.cacheSummary());

            pinnedTrimCase(repository);
        } finally {
            service.close();
        }
    }

    /**
     * 白盒验证淘汰的核心安全条件：仍有排队写的条目不能被淘汰。
     *
     * <p>真实写线程太快，很难稳定制造“所有条目都 dirty”的窗口，因此直接在
     * 仓储内存里放 9 条缓存（上限 8），给最旧的 p0 挂一个未完成的写操作，
     * 再调用 trim()：必须跳过 p0，淘汰 p1。</p>
     */
    private static void pinnedTrimCase(Repository<?, ?> repository) throws Exception {
        // 该仓储上限是 8；构造 9 条缓存、给最旧的 p0 挂一个未完成写操作，
        // trim 必须跳过 p0 并淘汰 p4..p8 中的 8 条以外部分。
        clearCache(repository);
        clearPending(repository);
        Map<String, Object> cache = cacheMap(repository);
        Map<String, Object> pending = pendingMap(repository);
        Class<?> operation = Class.forName(
                "cc.wecraft.octant.internal.data.SimpleRepository$Operation");
        var constructor = operation.getDeclaredConstructor(long.class, boolean.class);
        constructor.setAccessible(true);
        for (int i = 0; i < 9; i++) {
            cache.put("p" + i, "v" + i);
        }
        pending.put("p0", constructor.newInstance(1L, false));
        var trim = repository.getClass().getDeclaredMethod("trim");
        trim.setAccessible(true);
        trim.invoke(repository);
        check("pinned-survives-trim", cache.containsKey("p0") && cache.size() == 8,
                "cached=" + cache.keySet());
        clearPending(repository);
        clearCache(repository);
    }

    private static void unboundedCase(Path folder) throws Exception {
        SimpleDataService service = new SimpleDataService(
                Logger.getLogger("DataCacheCheck"), folder, new StubConfig(0));
        try {
            Repository<String, String> repository = service.store(DataDomain.of("cachetest"))
                    .repository("records", String.class, STRING_CODEC);
            for (int i = 0; i < 50; i++) {
                repository.save("k" + i, "v" + i);
            }
            service.store(DataDomain.of("cachetest")).flush();
            waitFor(() -> pending(repository) == 0, 5000);
            check("unbounded-zero", cached(repository) == 50, "cached=" + cached(repository));
        } finally {
            service.close();
        }
    }

    private static void negativeLimitCase(Path folder) throws Exception {
        String detail = "no error";
        try {
            SimpleDataService service = new SimpleDataService(
                    Logger.getLogger("DataCacheCheck"), folder, new StubConfig(-1));
            service.close();
        } catch (DataException error) {
            detail = String.valueOf(error.getMessage());
        }
        check("negative-limit-rejected", detail.contains("cache.max-entries"), detail);
    }

    private static void threadCheckCases(Path folder) throws Exception {
        Logger logger = Logger.getLogger("DataCacheCheckThread");
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    records.add(record);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            // strict：非主线程的任意仓储入口直接抛 IllegalStateException。
            SimpleDataService strictReject = new SimpleDataService(
                    logger, folder.resolve("strict-reject"), new StubConfig(0, "strict"), () -> false);
            String strictDetail = "no error";
            try {
                strictReject.store(DataDomain.of("threadtest"));
            } catch (IllegalStateException expected) {
                strictDetail = String.valueOf(expected.getMessage());
            } finally {
                strictReject.close();
            }
            check("thread-strict-rejects",
                    strictDetail.contains("thread-check=strict")
                            && strictDetail.contains("non-primary thread"),
                    strictDetail);

            // strict：主线程判定为 true 时正常读写。
            SimpleDataService strictPrimary = new SimpleDataService(
                    logger, folder.resolve("strict-primary"), new StubConfig(0, "strict"), () -> true);
            boolean primaryOk;
            try {
                DataStore store = strictPrimary.store(DataDomain.of("threadtest"));
                Repository<String, String> repository =
                        store.repository("records", String.class, STRING_CODEC);
                repository.save("main", "ok");
                store.flush();
                primaryOk = repository.find("main").filter("ok"::equals).isPresent();
            } finally {
                strictPrimary.close();
            }
            check("thread-strict-primary-ok", primaryOk, "save/find=" + primaryOk);

            // warn：非主线程只告警一次且不抛异常；主线程正常。
            AtomicBoolean primary = new AtomicBoolean(true);
            records.clear();
            SimpleDataService warnService = new SimpleDataService(
                    logger, folder.resolve("warn"), new StubConfig(0, "warn"), primary::get);
            boolean warnUsable;
            try {
                DataStore store = warnService.store(DataDomain.of("threadtest"));
                Repository<String, String> repository =
                        store.repository("records", String.class, STRING_CODEC);
                primary.set(false);
                records.clear();
                boolean firstEmpty = repository.find("missing").isEmpty();
                boolean secondEmpty = repository.find("missing-2").isEmpty();
                repository.save("async", "value");
                store.flush();
                warnUsable = firstEmpty && secondEmpty && records.size() == 1
                        && records.get(0).getMessage().contains("thread-check=warn");
            } finally {
                warnService.close();
            }
            check("thread-warn-once", warnUsable, "warnings=" + records.size());

            // off：非主线程不告警也不抛异常。
            records.clear();
            SimpleDataService offService = new SimpleDataService(
                    logger, folder.resolve("off"), new StubConfig(0, "off"), () -> false);
            boolean offOk;
            try {
                DataStore store = offService.store(DataDomain.of("threadtest"));
                Repository<String, String> repository =
                        store.repository("records", String.class, STRING_CODEC);
                repository.save("off", "value");
                store.flush();
                offOk = repository.find("off").filter("value"::equals).isPresent() && records.isEmpty();
            } finally {
                offService.close();
            }
            check("thread-off-silent", offOk, "warnings=" + records.size());
        } finally {
            logger.removeHandler(handler);
        }
    }

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
        }
        System.out.println("CHECK " + name + " " + (ok ? "ok" : "fail") + " " + detail);
    }

    private static void waitFor(Condition condition, long timeoutMillis) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMillis(timeoutMillis).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.test()) {
                return;
            }
            Thread.sleep(10);
        }
    }

    private static int cached(Repository<?, ?> repository) throws Exception {
        return (int) invoke(repository, "cachedEntries");
    }

    private static int pending(Repository<?, ?> repository) throws Exception {
        return (int) invoke(repository, "pendingWrites");
    }

    private static Object invoke(Repository<?, ?> repository, String method) throws Exception {
        var declared = repository.getClass().getDeclaredMethod(method);
        declared.setAccessible(true);
        return declared.invoke(repository);
    }

    @SuppressWarnings("unchecked")
    private static Set<String> cachedKeys(Repository<?, ?> repository) throws Exception {
        Field field = repository.getClass().getDeclaredField("cache");
        field.setAccessible(true);
        return new HashSet<>(((Map<String, ?>) field.get(repository)).keySet());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cacheMap(Repository<?, ?> repository) throws Exception {
        Field field = repository.getClass().getDeclaredField("cache");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(repository);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> pendingMap(Repository<?, ?> repository) throws Exception {
        Field field = repository.getClass().getDeclaredField("pending");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(repository);
    }

    private static void clearPending(Repository<?, ?> repository) throws Exception {
        pendingMap(repository).clear();
    }

    @SuppressWarnings("unchecked")
    private static void clearCache(Repository<?, ?> repository) throws Exception {
        Field field = repository.getClass().getDeclaredField("cache");
        field.setAccessible(true);
        ((Map<String, ?>) field.get(repository)).clear();
    }

    @SuppressWarnings("unchecked")
    private static Set<String> tombstones(Repository<?, ?> repository) throws Exception {
        Field field = repository.getClass().getDeclaredField("pendingDeletes");
        field.setAccessible(true);
        return new HashSet<>((Set<String>) field.get(repository));
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            List<Path> ordered = paths.sorted((left, right) -> right.getNameCount() - left.getNameCount())
                    .toList();
            for (Path path : ordered) {
                Files.deleteIfExists(path);
            }
        }
    }

    @FunctionalInterface
    private interface Condition {
        boolean test() throws Exception;
    }

    /** 只实现 data.yml 用到的键；其余走 ConfigFile 的默认值。 */
    private static final class StubConfig implements ConfigFile {

        private final Map<String, Object> values = new HashMap<>();

        private StubConfig(int cacheMaxEntries) {
            this(cacheMaxEntries, "warn");
        }

        private StubConfig(int cacheMaxEntries, String threadCheck) {
            values.put("storage", "sqlite");
            values.put("sqlite.file", "data/cache-check.db");
            values.put("sqlite.journal-mode", "WAL");
            values.put("sqlite.synchronous", "NORMAL");
            values.put("cache.max-entries", cacheMaxEntries);
            values.put("thread-check", threadCheck);
        }

        @Override
        public String name() {
            return "modules/data";
        }

        @Override
        public Path path() {
            return Path.of("modules/data.yml");
        }

        @Override
        public int schemaVersion() {
            return 1;
        }

        @Override
        public String module() {
            return "data";
        }

        @Override
        public boolean has(String key) {
            return values.containsKey(key);
        }

        @Override
        public String getString(String key) {
            Object value = values.get(key);
            return value == null ? null : value.toString();
        }

        @Override
        public String getString(String key, String fallback) {
            Object value = values.get(key);
            return value == null ? fallback : value.toString();
        }

        @Override
        public int getInt(String key, int fallback) {
            Object value = values.get(key);
            return value instanceof Integer number ? number : fallback;
        }

        @Override
        public long getLong(String key, long fallback) {
            return fallback;
        }

        @Override
        public double getDouble(String key, double fallback) {
            return fallback;
        }

        @Override
        public boolean getBoolean(String key, boolean fallback) {
            return fallback;
        }

        @Override
        public Duration getDuration(String key, Duration fallback) {
            return fallback;
        }

        @Override
        public List<String> getStringList(String key) {
            return List.of();
        }

        @Override
        public Set<String> keys() {
            return values.keySet();
        }
    }
}

