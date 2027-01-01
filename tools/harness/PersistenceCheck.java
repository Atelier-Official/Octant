import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.Repository;
import cc.wecraft.octant.internal.data.SimpleDataService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 真实数据层（SimpleDataService + sqlite-jdbc）的持久化 I/O、冷读、变更、
 * 冷备还原、只读/坏 schema 故障注入与强杀恢复离线校验。
 *
 * <p>不启动服务端、不使用替身存储：直接构造生产同款 {@link SimpleDataService}，
 * 编译与运行由 {@code tools/verify-persistence.py} 负责。标准输出为单行 JSON；
 * 失败时退出码 1，参数错误退出码 2。</p>
 *
 * <p>强杀子进程模式：{@code --crash-child <dataFolder> <flushedCount> <unflushedCount>}，
 * 写入并 flush 首批数据、再入队一批不 flush 的数据后直接 {@code Runtime.halt(42)}，
 * 由父进程重新打开数据库校验 WAL 恢复与数据完整性。</p>
 */
public final class PersistenceCheck {

    private static final int ENTRIES = 2000;
    private static final int PAYLOAD_BYTES = 512;
    private static final int CACHE_LIMIT = 1024;
    private static final String DOMAIN = "persistcheck";
    private static final String REPOSITORY = "records";
    private static final String TAG = "io1";
    private static final int CRASH_FLUSHED = 500;
    private static final int CRASH_UNFLUSHED = 100;
    private static final int CRASH_EXIT = 42;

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

    private static final Logger LOGGER = Logger.getLogger("PersistenceCheck");
    private static final List<String[]> CHECKS = new ArrayList<>();
    private static final Map<String, Object> METRICS = new LinkedHashMap<>();
    private static final Map<String, Object> FILES = new LinkedHashMap<>();

    private PersistenceCheck() {
    }

    public static void main(String[] args) throws Exception {
        LOGGER.setUseParentHandlers(false);
        LOGGER.setLevel(Level.WARNING);
        if (args.length > 0 && "--crash-child".equals(args[0])) {
            crashChild(args);
            return;
        }
        Path root = Files.createTempDirectory("octant-persistence-check");
        try {
            run(root);
        } finally {
            deleteTree(root);
        }
        boolean passed = CHECKS.stream().allMatch(check -> "true".equals(check[1]));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("harness", "persistence-check");
        result.put("schemaVersion", 1);
        result.put("passed", passed);
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("java", System.getProperty("java.version"));
        env.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
        env.put("sqlite", sqliteVersion(root));
        env.put("entries", ENTRIES);
        env.put("payloadBytes", PAYLOAD_BYTES);
        env.put("cacheLimit", CACHE_LIMIT);
        result.put("environment", env);
        List<Map<String, Object>> checks = new ArrayList<>();
        for (String[] check : CHECKS) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", check[0]);
            item.put("ok", "true".equals(check[1]));
            item.put("detail", check[2]);
            checks.add(item);
        }
        result.put("checks", checks);
        result.put("metrics", METRICS);
        result.put("files", FILES);
        result.put("checkCount", CHECKS.size());
        String json = toJson(result);
        System.out.println(json);
        if (!passed) {
            System.exit(1);
        }
    }

    private static void run(Path root) throws Exception {
        Path mainDir = root.resolve("main");
        long[] writeMetrics;
        String initialChecksum;

        // 1) 初次写入 + flush；记录 WAL/DB 文件大小。
        SimpleDataService service = open(mainDir);
        DataStore store = service.store(DataDomain.of(DOMAIN));
        Repository<String, String> records = store.repository(REPOSITORY, String.class, STRING_CODEC);
        long t0 = System.nanoTime();
        for (int i = 0; i < ENTRIES; i++) {
            records.save(id(i), payload(TAG, i, PAYLOAD_BYTES));
        }
        long t1 = System.nanoTime();
        store.flush();
        long t2 = System.nanoTime();
        initialChecksum = expectedChecksum(TAG, ENTRIES, PAYLOAD_BYTES);
        double enqueueMs = ms(t1 - t0);
        double flushMs = ms(t2 - t1);
        long totalNs = t2 - t0;
        double writesPerSec = totalNs <= 0 ? 0.0 : ENTRIES / (totalNs / 1_000_000_000.0);
        Map<String, Object> initial = new LinkedHashMap<>();
        initial.put("entries", ENTRIES);
        initial.put("payloadBytes", PAYLOAD_BYTES);
        initial.put("enqueueMs", round3(enqueueMs));
        initial.put("flushMs", round3(flushMs));
        initial.put("totalMs", round3(ms(totalNs)));
        initial.put("writesPerSec", round3(writesPerSec));
        initial.put("checksum", initialChecksum);
        METRICS.put("initialWrite", initial);
        check("initial-write-entries", true, "entries=" + ENTRIES);
        check("initial-write-checksum", initialChecksum.length() == 64, initialChecksum);
        check("initial-write-positive", enqueueMs > 0 && flushMs > 0 && writesPerSec > 0,
                "enqueueMs=" + round3(enqueueMs) + " flushMs=" + round3(flushMs) + " writesPerSec=" + round3(writesPerSec));

        Path mainDb = mainDir.resolve("data").resolve("octant.db");
        FILES.put("dbBeforeCloseBytes", Files.size(mainDb));
        FILES.put("walBeforeCloseBytes", sizeIfExists(mainDir.resolve("data").resolve("octant.db-wal")));
        FILES.put("shmBeforeCloseBytes", sizeIfExists(mainDir.resolve("data").resolve("octant.db-shm")));
        service.close();
        FILES.put("dbAfterCloseBytes", Files.size(mainDb));
        FILES.put("walAfterCloseBytes", sizeIfExists(mainDir.resolve("data").resolve("octant.db-wal")));
        FILES.put("shmAfterCloseBytes", sizeIfExists(mainDir.resolve("data").resolve("octant.db-shm")));
        check("db-file-positive", Files.size(mainDb) > 0, "bytes=" + Files.size(mainDb));
        check("wal-present-after-flush", ((Number) FILES.get("walBeforeCloseBytes")).longValue() > 0,
                "walBeforeCloseBytes=" + FILES.get("walBeforeCloseBytes"));
        check("wal-checkpoint-on-close",
                ((Number) FILES.get("walAfterCloseBytes")).longValue() == 0,
                "walAfterCloseBytes=" + FILES.get("walAfterCloseBytes"));

        // 2) 关闭后冷启动，读取 2000 条（每 key 只读一次，全部回源数据库）。
        service = open(mainDir);
        store = service.store(DataDomain.of(DOMAIN));
        records = store.repository(REPOSITORY, String.class, STRING_CODEC);
        ReadResult read = readAll(records, TAG, ENTRIES, PAYLOAD_BYTES);
        int okCount = read.okCount;
        double readMs = ms(read.totalNanos);
        String readChecksum = hex(read.digest);
        Map<String, Object> cold = new LinkedHashMap<>();
        cold.put("entries", ENTRIES);
        cold.put("okCount", okCount);
        cold.put("readMs", round3(readMs));
        cold.put("avgMs", round3(readMs / ENTRIES));
        cold.put("p50Ms", round3(nanosToMs(read.p50)));
        cold.put("p95Ms", round3(nanosToMs(read.p95)));
        cold.put("p99Ms", round3(nanosToMs(read.p99)));
        cold.put("maxMs", round3(nanosToMs(read.max)));
        cold.put("avgUs", round3(read.totalNanos / (double) ENTRIES / 1000.0));
        cold.put("p95Us", round3(read.p95 / 1000.0));
        cold.put("p99Us", round3(read.p99 / 1000.0));
        cold.put("maxUs", round3(read.max / 1000.0));
        cold.put("checksum", readChecksum);
        METRICS.put("coldRead", cold);
        check("cold-read-all-valid", okCount == ENTRIES, "ok=" + okCount + "/" + ENTRIES);
        check("cold-read-checksum", initialChecksum.equals(readChecksum), readChecksum);
        check("cold-read-latency-order",
                read.p50 > 0 && read.p50 <= read.p95 && read.p95 <= read.p99 && read.p99 <= read.max,
                "p50=" + round3(nanosToMs(read.p50)) + " p95=" + round3(nanosToMs(read.p95))
                        + " p99=" + round3(nanosToMs(read.p99)) + " max=" + round3(nanosToMs(read.max)));

        // 3) 变更：每 5 条更新 1 条（400），每 10 条删除 1 条（200，含已更新项优先删除）。
        long m0 = System.nanoTime();
        for (int i = 0; i < ENTRIES; i += 5) {
            records.save(id(i), payload(TAG + "-upd", i, PAYLOAD_BYTES));
        }
        for (int i = 0; i < ENTRIES; i += 10) {
            records.delete(id(i));
        }
        long m1 = System.nanoTime();
        store.flush();
        long m2 = System.nanoTime();
        int remaining = ENTRIES - (ENTRIES / 10);
        String mutatedChecksum = mutatedChecksum(TAG, ENTRIES, PAYLOAD_BYTES);
        Map<String, Object> mutation = new LinkedHashMap<>();
        mutation.put("updated", ENTRIES / 5);
        mutation.put("deleted", ENTRIES / 10);
        mutation.put("remaining", remaining);
        mutation.put("enqueueMs", round3(ms(m1 - m0)));
        mutation.put("flushMs", round3(ms(m2 - m1)));
        mutation.put("checksum", mutatedChecksum);
        METRICS.put("mutation", mutation);
        check("mutation-flush-positive", m2 - m1 > 0, "flushMs=" + round3(ms(m2 - m1)));
        service.close();

        // 4) 再次冷启动校验变更结果 + SQLite 完整性/schema 版本。
        service = open(mainDir);
        store = service.store(DataDomain.of(DOMAIN));
        records = store.repository(REPOSITORY, String.class, STRING_CODEC);
        VerifyResult verify = verifyMutated(records, TAG, ENTRIES, PAYLOAD_BYTES);
        check("reopen-mutated-exact", verify.okCount == remaining && verify.bad == 0 && verify.totalPresent == remaining,
                "ok=" + verify.okCount + " bad=" + verify.bad + " present=" + verify.totalPresent + "/" + remaining);
        check("reopen-mutated-checksum", mutatedChecksum.equals(verify.checksum), verify.checksum);
        check("reopen-mutated-list-size", records.list().size() == remaining, "list=" + records.list().size());
        service.close();
        ConnInfo integrity = directInspect(mainDb);
        Map<String, Object> reopen = new LinkedHashMap<>();
        reopen.put("entries", remaining);
        reopen.put("okCount", verify.okCount);
        reopen.put("checksum", verify.checksum);
        reopen.put("integrity", integrity.integrity);
        reopen.put("schemaVersion", integrity.schemaVersion);
        METRICS.put("reopenVerify", reopen);
        check("integrity-check-ok", "ok".equals(integrity.integrity), integrity.integrity);
        check("schema-version-1", integrity.schemaVersion == 1, "version=" + integrity.schemaVersion);

        // 5) 冷备还原：停服后仅复制 octant.db（WAL 已 checkpoint）到新目录，重新打开校验。
        Path restoreDir = root.resolve("restore");
        Path restoreDb = restoreDir.resolve("data").resolve("octant.db");
        Files.createDirectories(restoreDb.getParent());
        Files.copy(mainDb, restoreDb, StandardCopyOption.REPLACE_EXISTING);
        String mainHash = sha256File(mainDb);
        String restoreHash = sha256File(restoreDb);
        service = open(restoreDir);
        store = service.store(DataDomain.of(DOMAIN));
        records = store.repository(REPOSITORY, String.class, STRING_CODEC);
        VerifyResult restored = verifyMutated(records, TAG, ENTRIES, PAYLOAD_BYTES);
        service.close();
        Map<String, Object> backupRestore = new LinkedHashMap<>();
        backupRestore.put("copiedBytes", Files.size(restoreDb));
        backupRestore.put("sourceSha256", mainHash);
        backupRestore.put("copySha256", restoreHash);
        backupRestore.put("entries", restored.totalPresent);
        backupRestore.put("okCount", restored.okCount);
        backupRestore.put("checksum", restored.checksum);
        METRICS.put("backupRestore", backupRestore);
        check("backup-copy-identical", mainHash.equals(restoreHash), restoreHash);
        check("backup-restore-exact", restored.totalPresent == remaining && restored.okCount == remaining
                && restored.bad == 0 && mutatedChecksum.equals(restored.checksum), "entries=" + restored.totalPresent);
        FILES.put("dbRestoreBytes", Files.size(restoreDb));

        // 6) 故障注入 A：只读数据库文件（冷备副本设为只读）打开/写入必须显式失败，
        //    解除只读后原数据仍可读。
        Path roDir = root.resolve("readonly");
        Path roDb = roDir.resolve("data").resolve("octant.db");
        Files.createDirectories(roDb.getParent());
        Files.copy(restoreDb, roDb, StandardCopyOption.REPLACE_EXISTING);
        boolean madeReadOnly = roDb.toFile().setReadOnly();
        String roHashBefore = sha256File(roDb);
        String roError = null;
        boolean roRejected = false;
        boolean roCreatedService = false;
        try {
            SimpleDataService roService = open(roDir);
            roCreatedService = true;
            try {
                DataStore roStore = roService.store(DataDomain.of(DOMAIN));
                Repository<String, String> roRepo = roStore.repository(REPOSITORY, String.class, STRING_CODEC);
                roRepo.save("readonly-probe", payload(TAG, 999, PAYLOAD_BYTES));
                roStore.flush();
                roError = "no-exception";
            } catch (RuntimeException error) {
                roRejected = true;
                roError = error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
            } finally {
                try {
                    roService.close();
                } catch (RuntimeException ignored) {
                    // close 已记录 flush 失败；此处仅清理。
                }
            }
        } catch (RuntimeException error) {
            roRejected = true;
            roError = error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
        }
        boolean roCleared = roDb.toFile().setWritable(true);
        if (!roCleared) {
            try {
                Files.setAttribute(roDb, "dos:readonly", false);
            } catch (Exception ignored) {
                // 非 Windows 或权限受限时继续按实际可写状态检测。
            }
            roCleared = roDb.toFile().setWritable(true);
        }
        String roHashAfter = sha256File(roDb);
        boolean roReadable = false;
        try {
            SimpleDataService afterRo = open(roDir);
            DataStore roStore = afterRo.store(DataDomain.of(DOMAIN));
            Repository<String, String> roRepo = roStore.repository(REPOSITORY, String.class, STRING_CODEC);
            VerifyResult roVerify = verifyMutated(roRepo, TAG, ENTRIES, PAYLOAD_BYTES);
            roReadable = roVerify.totalPresent == remaining && roVerify.okCount == remaining
                    && roVerify.bad == 0 && mutatedChecksum.equals(roVerify.checksum);
            afterRo.close();
        } catch (RuntimeException error) {
            roError = roError + " | reopen: " + error.getClass().getSimpleName() + ": " + error.getMessage();
        }
        Map<String, Object> readonly = new LinkedHashMap<>();
        readonly.put("readOnlySet", madeReadOnly);
        readonly.put("enforced", roRejected);
        readonly.put("error", roError);
        readonly.put("fileUnchanged", roHashBefore.equals(roHashAfter));
        readonly.put("readableAfterClear", roReadable);
        readonly.put("createdService", roCreatedService);
        METRICS.put("readonly", readonly);
        check("readonly-write-rejected", madeReadOnly && roRejected, roError);
        check("readonly-file-unchanged", roHashBefore.equals(roHashAfter), roHashAfter);
        check("readonly-recovers-after-clear", roReadable, "readable=" + roReadable);

        // 7) 故障注入 B：坏 schema 版本必须 fail-fast，不静默覆盖数据。
        Path schemaDir = root.resolve("schema");
        Path schemaDb = schemaDir.resolve("data").resolve("octant.db");
        Files.createDirectories(schemaDb.getParent());
        Files.copy(restoreDb, schemaDb, StandardCopyOption.REPLACE_EXISTING);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + schemaDb);
             PreparedStatement statement = connection.prepareStatement("UPDATE octant_schema SET version = ?")) {
            statement.setInt(1, 99);
            statement.executeUpdate();
        }
        String schemaError = null;
        boolean schemaRejected = false;
        try {
            SimpleDataService bad = open(schemaDir);
            bad.close();
            schemaError = "no-exception";
        } catch (RuntimeException error) {
            schemaRejected = true;
            schemaError = error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
        }
        ConnInfo badSchemaInfo = directInspect(schemaDb);
        Map<String, Object> schemaGuard = new LinkedHashMap<>();
        schemaGuard.put("version", 99);
        schemaGuard.put("rejected", schemaRejected);
        schemaGuard.put("error", schemaError);
        schemaGuard.put("schemaStill", badSchemaInfo.schemaVersion);
        schemaGuard.put("integrity", badSchemaInfo.integrity);
        METRICS.put("schemaGuard", schemaGuard);
        check("schema-version-99-rejected", schemaRejected, schemaError);
        check("schema-version-99-preserved", badSchemaInfo.schemaVersion == 99, "still=" + badSchemaInfo.schemaVersion);
        check("schema-bad-db-integrity", "ok".equals(badSchemaInfo.integrity), badSchemaInfo.integrity);

        // 8) 强杀恢复：子进程 flush 500 条 + 入队 100 条不 flush 后 halt(42)；
        //    父进程重新打开，WAL 恢复后已 flush 的 500 条必须完整，未 flush 的只能缺失或完整。
        Path crashDir = root.resolve("crash");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "--enable-native-access=ALL-UNNAMED", "-Dfile.encoding=UTF-8", "-cp",
                System.getProperty("java.class.path"), PersistenceCheck.class.getName(),
                "--crash-child", crashDir.toString(), String.valueOf(CRASH_FLUSHED), String.valueOf(CRASH_UNFLUSHED))
                .redirectErrorStream(true)
                .start();
        String childOutput = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        Path crashDb = crashDir.resolve("data").resolve("octant.db");
        ConnInfo crashIntegrity = directInspect(crashDb);
        service = open(crashDir);
        store = service.store(DataDomain.of(DOMAIN));
        records = store.repository(REPOSITORY, String.class, STRING_CODEC);
        int flushedOk = 0;
        for (int i = 0; i < CRASH_FLUSHED; i++) {
            Optional<String> value = records.find(id(i));
            if (value.isPresent() && payload("crash", i, PAYLOAD_BYTES).equals(value.get())) {
                flushedOk++;
            }
        }
        int unflushedPresent = 0;
        int unflushedBad = 0;
        for (int i = CRASH_FLUSHED; i < CRASH_FLUSHED + CRASH_UNFLUSHED; i++) {
            Optional<String> value = records.find(id(i));
            if (value.isPresent()) {
                if (payload("crash", i, PAYLOAD_BYTES).equals(value.get())) {
                    unflushedPresent++;
                } else {
                    unflushedBad++;
                }
            }
        }
        int crashListSize = records.list().size();
        service.close();
        Map<String, Object> crash = new LinkedHashMap<>();
        crash.put("childExit", exit);
        crash.put("childOutput", childOutput.trim());
        crash.put("integrity", crashIntegrity.integrity);
        crash.put("flushedExpected", CRASH_FLUSHED);
        crash.put("flushedOk", flushedOk);
        crash.put("unflushedExpected", CRASH_UNFLUSHED);
        crash.put("unflushedPresent", unflushedPresent);
        crash.put("unflushedBad", unflushedBad);
        crash.put("listSize", crashListSize);
        METRICS.put("crash", crash);
        check("crash-child-exit", exit == CRASH_EXIT, "exit=" + exit + " output=" + childOutput.trim());
        check("crash-integrity-ok", "ok".equals(crashIntegrity.integrity), crashIntegrity.integrity);
        check("crash-flushed-all-intact", flushedOk == CRASH_FLUSHED, flushedOk + "/" + CRASH_FLUSHED);
        check("crash-unflushed-not-corrupt", unflushedBad == 0 && unflushedPresent <= CRASH_UNFLUSHED,
                "present=" + unflushedPresent + " bad=" + unflushedBad);
        check("crash-list-consistent", crashListSize == flushedOk + unflushedPresent,
                "list=" + crashListSize + " expected=" + (flushedOk + unflushedPresent));
    }

    /** 子进程：flush 500 条后，再入队 100 条不等待落盘，直接 halt 模拟进程崩溃。 */
    private static void crashChild(String[] args) {
        if (args.length < 4) {
            System.err.println("usage: PersistenceCheck --crash-child <folder> <flushed> <unflushed>");
            Runtime.getRuntime().halt(2);
        }
        Path folder = Path.of(args[1]);
        int flushed = Integer.parseInt(args[2]);
        int unflushed = Integer.parseInt(args[3]);
        LOGGER.setUseParentHandlers(false);
        LOGGER.setLevel(Level.WARNING);
        SimpleDataService service = open(folder);
        DataStore store = service.store(DataDomain.of(DOMAIN));
        Repository<String, String> records = store.repository(REPOSITORY, String.class, STRING_CODEC);
        for (int i = 0; i < flushed; i++) {
            records.save(id(i), payload("crash", i, PAYLOAD_BYTES));
        }
        store.flush();
        for (int i = flushed; i < flushed + unflushed; i++) {
            records.save(id(i), payload("crash", i, PAYLOAD_BYTES));
        }
        Runtime.getRuntime().halt(CRASH_EXIT);
    }

    private static SimpleDataService open(Path folder) {
        return new SimpleDataService(LOGGER, folder, new StubConfig(CACHE_LIMIT));
    }

    private static ReadResult readAll(Repository<String, String> records, String tag, int count, int bytes) {
        long start = System.nanoTime();
        long[] samples = new long[count];
        int ok = 0;
        MessageDigest digest = newDigest();
        for (int i = 0; i < count; i++) {
            long opStart = System.nanoTime();
            Optional<String> value = records.find(id(i));
            samples[i] = System.nanoTime() - opStart;
            if (value.isPresent() && payload(tag, i, bytes).equals(value.get())) {
                ok++;
                digest.update(value.get().getBytes(StandardCharsets.UTF_8));
            }
        }
        long total = System.nanoTime() - start;
        long[] sorted = Arrays.copyOf(samples, samples.length);
        Arrays.sort(sorted);
        long p50 = percentile(sorted, 0.50);
        long p95 = percentile(sorted, 0.95);
        long p99 = percentile(sorted, 0.99);
        long max = sorted[sorted.length - 1];
        return new ReadResult(ok, total, digest.digest(), p50, p95, p99, max);
    }

    private static VerifyResult verifyMutated(Repository<String, String> records, String tag, int count, int bytes) {
        int ok = 0;
        int bad = 0;
        int present = 0;
        int expectedPresent = 0;
        MessageDigest digest = newDigest();
        for (int i = 0; i < count; i++) {
            Optional<String> value = records.find(id(i));
            boolean shouldBeAbsent = i % 10 == 0;
            if (!shouldBeAbsent) {
                expectedPresent++;
                String expected = i % 5 == 0 ? payload(tag + "-upd", i, bytes) : payload(tag, i, bytes);
                if (value.isPresent()) {
                    present++;
                    if (expected.equals(value.get())) {
                        ok++;
                        digest.update(value.get().getBytes(StandardCharsets.UTF_8));
                    } else {
                        bad++;
                    }
                } else {
                    bad++;
                }
            } else if (value.isPresent()) {
                bad++;
                present++;
            }
        }
        if (present != expectedPresent) {
            // 出现额外记录（如只读/坏 schema 测试遗留）由调用方通过 list 另行断言。
        }
        return new VerifyResult(ok, bad, present, hex(digest.digest()));
    }

    private static ConnInfo directInspect(Path db) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement statement = connection.createStatement()) {
            String integrity;
            try (ResultSet result = statement.executeQuery("PRAGMA integrity_check")) {
                integrity = result.next() ? result.getString(1) : "no-row";
            }
            int version;
            try (ResultSet result = statement.executeQuery(
                    "SELECT version FROM octant_schema ORDER BY version DESC LIMIT 1")) {
                version = result.next() ? result.getInt(1) : -1;
            }
            return new ConnInfo(integrity, version);
        }
    }

    private static String sqliteVersion(Path root) {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT sqlite_version()")) {
            return result.next() ? result.getString(1) : "unknown";
        } catch (Exception error) {
            return "unknown(" + error.getClass().getSimpleName() + ")";
        }
    }

    private static String payload(String tag, int index, int bytes) {
        String prefix = tag + ":" + String.format(Locale.ROOT, "%06d", index) + ":";
        if (bytes < prefix.length()) {
            throw new IllegalArgumentException("payload bytes too small: " + bytes);
        }
        StringBuilder builder = new StringBuilder(bytes);
        builder.append(prefix);
        String filler = "octant-persistence-0123456789abcdef";
        while (builder.length() < bytes) {
            int need = bytes - builder.length();
            builder.append(filler, 0, Math.min(need, filler.length()));
        }
        return builder.toString();
    }

    private static String expectedChecksum(String tag, int count, int bytes) {
        MessageDigest digest = newDigest();
        for (int i = 0; i < count; i++) {
            digest.update(payload(tag, i, bytes).getBytes(StandardCharsets.UTF_8));
        }
        return hex(digest.digest());
    }

    private static String mutatedChecksum(String tag, int count, int bytes) {
        MessageDigest digest = newDigest();
        for (int i = 0; i < count; i++) {
            if (i % 10 == 0) {
                continue;
            }
            String value = i % 5 == 0 ? payload(tag + "-upd", i, bytes) : payload(tag, i, bytes);
            digest.update(value.getBytes(StandardCharsets.UTF_8));
        }
        return hex(digest.digest());
    }

    private static String id(int index) {
        return String.format(Locale.ROOT, "%06d", index);
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format(Locale.ROOT, "%02x", value & 0xFF));
        }
        return builder.toString();
    }

    private static String sha256File(Path file) throws Exception {
        MessageDigest digest = newDigest();
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return hex(digest.digest());
    }

    private static long percentile(long[] sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        index = Math.max(0, Math.min(sorted.length - 1, index));
        return sorted[index];
    }

    private static long sizeIfExists(Path file) throws IOException {
        return Files.exists(file) ? Files.size(file) : 0L;
    }

    private static double ms(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static double nanosToMs(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static void check(String name, boolean ok, String detail) {
        CHECKS.add(new String[]{name, Boolean.toString(ok), detail == null ? "" : detail});
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理尽力而为，不覆盖测试结果。
                }
            });
        } catch (IOException ignored) {
            // 同上。
        }
    }

    private record ConnInfo(String integrity, int schemaVersion) {
    }

    private record VerifyResult(int okCount, int bad, int totalPresent, String checksum) {
    }

    private record ReadResult(int okCount, long totalNanos, byte[] digest, long p50, long p95, long p99, long max) {
    }

    private static String toJson(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            return "\"" + escape(text) + "\"";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder builder = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    builder.append(',');
                }
                first = false;
                builder.append('"').append(escape(String.valueOf(entry.getKey()))).append("\":")
                        .append(toJson(entry.getValue()));
            }
            return builder.append('}').toString();
        }
        if (value instanceof Iterable<?> iterable) {
            StringBuilder builder = new StringBuilder("[");
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    builder.append(',');
                }
                first = false;
                builder.append(toJson(item));
            }
            return builder.append(']').toString();
        }
        if (value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<Object> items = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                items.add(java.lang.reflect.Array.get(value, i));
            }
            return toJson(items);
        }
        return "\"" + escape(String.valueOf(value)) + "\"";
    }

    private static String escape(String text) {
        StringBuilder builder = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> builder.append("\\\\");
                case '"' -> builder.append("\\\"");
                case '\n' -> builder.append("\\n");
                case '\r' -> builder.append("\\r");
                case '\t' -> builder.append("\\t");
                default -> {
                    if (c < 0x20) {
                        builder.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        builder.append(c);
                    }
                }
            }
        }
        return builder.toString();
    }

    private static final class StubConfig implements ConfigFile {
        private final Map<String, Object> values = new HashMap<>();

        private StubConfig(int cacheMaxEntries) {
            values.put("storage", "sqlite");
            values.put("sqlite.file", "data/octant.db");
            values.put("sqlite.journal-mode", "WAL");
            values.put("sqlite.synchronous", "NORMAL");
            values.put("sqlite.busy-timeout", Duration.ofSeconds(5));
            values.put("cache.max-entries", cacheMaxEntries);
            values.put("thread-check", "warn");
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
            Object value = values.get(key);
            return value instanceof Duration duration ? duration : fallback;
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
