package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.Repository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * JDBC 仓储实现，SQLite 与 MySQL 共用。
 *
 * <p>所有方法用 {@code synchronized} 保护，不是为了高并发，而是保证
 * “缓存修改 + 提交写任务”的顺序与调用顺序一致。真正的 I/O 仍在 data 服务
 * 的单写线程里执行，所以这里持锁时间只覆盖内存与队列提交。</p>
 *
 * <p>缓存不是持久化真相：写任务失败时缓存可能仍保留新值，flush 会把失败
 * 抛给关服路径；下次启动以数据库中最后一次成功写入为准。</p>
 *
 * <p>缓存有界：{@code max-entries} 大于 0 时按访问顺序做 LRU 淘汰，只淘汰
 * 已经没有任何排队写操作的条目。仍有写任务在队列里的条目会被暂时保留，
 * 否则“save 之后立刻 find”可能读到数据库里的旧值。淘汰只影响内存，读回
 * 时由 {@code find()} 重新查库并回填。</p>
 */
final class SimpleRepository<T, ID> implements Repository<T, ID> {

    private final SimpleDataService service;
    private final DataThreadGuard threadGuard;
    private final DataDomain domain;
    private final String name;
    private final Class<T> type;
    private final Codec<T> codec;
    private final Logger logger;
    private final int maxEntries;

    /** 访问顺序 Map：迭代顺序为“最近最少使用 → 最近使用”，淘汰从队首开始。 */
    private final Map<String, T> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<String> pendingDeletes = new HashSet<>();
    /** 已提交但尚未完成的写操作；同一 key 以最后一次提交为准。 */
    private final Map<String, Operation> pending = new HashMap<>();
    private long nextSequence;
    private boolean warnedOvershoot;

    SimpleRepository(SimpleDataService service, DataThreadGuard threadGuard, DataDomain domain, String name,
                     Class<T> type, Codec<T> codec, Logger logger, int maxEntries) {
        this.service = service;
        this.threadGuard = threadGuard;
        this.domain = domain;
        this.name = name;
        this.type = type;
        this.codec = codec;
        this.logger = logger;
        this.maxEntries = maxEntries;
    }

    Class<T> type() {
        return type;
    }

    Codec<T> codec() {
        return codec;
    }

    @Override
    public synchronized Optional<T> find(ID id) {
        threadGuard.check("find", domain, name);
        String key = key(id);
        if (pendingDeletes.contains(key)) {
            return Optional.empty();
        }
        T cached = cache.get(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<String> payload = service.readEntry(domain, name, key);
        if (payload.isEmpty()) {
            return Optional.empty();
        }
        T value = decode(payload.get());
        cache.put(key, value);
        trim();
        return Optional.of(value);
    }

    @Override
    public synchronized void save(ID id, T value) {
        threadGuard.check("save", domain, name);
        Objects.requireNonNull(value, "value");
        String key = key(id);
        String payload = encode(value);
        pendingDeletes.remove(key);
        cache.put(key, value);
        long sequence = ++nextSequence;
        // 先标记为 dirty 再裁剪：否则新写入的条目在队列里还没有位置，可能被
        // 当成干净条目立刻淘汰，紧接着的 find 就会读到数据库旧值。
        pending.put(key, new Operation(sequence, false));
        trim();
        try {
            service.writeEntry(domain, name, key, payload,
                    () -> writeCompleted(key, sequence, false));
        } catch (RuntimeException error) {
            forget(key, sequence, false);
            trim();
            throw error;
        }
    }

    @Override
    public synchronized boolean delete(ID id) {
        threadGuard.check("delete", domain, name);
        String key = key(id);
        boolean cached = cache.remove(key) != null;
        // 先记墓碑：异步 DELETE 完成前，find 不能从数据库重新读到旧行。
        pendingDeletes.add(key);
        long sequence = ++nextSequence;
        pending.put(key, new Operation(sequence, true));
        try {
            service.deleteEntry(domain, name, key,
                    () -> writeCompleted(key, sequence, true));
        } catch (RuntimeException error) {
            forget(key, sequence, true);
            throw error;
        }
        trim();
        return cached;
    }

    @Override
    public synchronized List<T> list() {
        threadGuard.check("list", domain, name);
        // 以数据库行序为基准，再叠加尚未落盘的缓存写；这样 /octant 诊断或
        // 业务分页立刻能看到刚保存的值，不会因异步写而出现“保存后列表为空”。
        //
        // 注意：这里刻意不把整表回填进 cache。list() 常用于诊断或遍历大表，
        // 回填会绕过 max-entries 把缓存重新撑到全表大小。
        TreeMap<String, T> merged = new TreeMap<>();
        Set<String> present = new HashSet<>();
        for (SimpleDataService.Row row : service.readRepository(domain, name)) {
            present.add(row.id());
            if (!pendingDeletes.contains(row.id())) {
                merged.put(row.id(), decode(row.payload()));
            }
        }
        // 数据库里已经不存在的墓碑可以清掉；仍存在说明 DELETE 还在队列里。
        pendingDeletes.removeIf(key -> !present.contains(key) && !pending.containsKey(key));
        merged.putAll(cache);
        return List.copyOf(merged.values());
    }

    /** 当前缓存条目数，供诊断与离线校验使用。 */
    synchronized int cachedEntries() {
        return cache.size();
    }

    /** 当前尚未完成的写操作数，供诊断使用。 */
    synchronized int pendingWrites() {
        return pending.size();
    }

    /**
     * 淘汰超出上限的“干净”条目。dirty 条目（仍有写任务）不能被淘汰：
     * 否则异步写还没落盘时被淘汰，紧接着的 find 会从数据库读到旧值。
     */
    private void trim() {
        if (maxEntries <= 0) {
            return;
        }
        int over = cache.size() - maxEntries;
        if (over <= 0) {
            warnedOvershoot = false;
            return;
        }
        Iterator<Map.Entry<String, T>> iterator = cache.entrySet().iterator();
        while (over > 0 && iterator.hasNext()) {
            Map.Entry<String, T> entry = iterator.next();
            if (pending.containsKey(entry.getKey())) {
                continue;
            }
            iterator.remove();
            over--;
        }
        if (over > 0) {
            if (!warnedOvershoot) {
                warnedOvershoot = true;
                logger.warning("Data cache " + domain + '/' + name + " exceeds max-entries="
                        + maxEntries + " by " + over + " pinned entries;"
                        + " it will shrink as the writer drains");
            }
        } else {
            warnedOvershoot = false;
        }
    }

    /** 写任务完成回调；只有它仍是最新一次提交时才清理状态，避免旧回调误清新墓碑。 */
    private synchronized void writeCompleted(String key, long sequence, boolean delete) {
        forget(key, sequence, delete);
        trim();
    }

    private void forget(String key, long sequence, boolean delete) {
        Operation current = pending.get(key);
        if (current == null || current.sequence != sequence) {
            return;
        }
        pending.remove(key);
        if (delete) {
            pendingDeletes.remove(key);
        }
    }

    private String key(ID id) {
        Objects.requireNonNull(id, "id");
        String value = id.toString();
        if (value.isEmpty() || value.length() > 128) {
            throw new DataException("repository id must be 1..128 characters: " + value.length());
        }
        return value;
    }

    private String encode(T value) {
        try {
            String payload = codec.encode(value);
            if (payload == null) {
                throw new DataException("codec returned null for " + domain + '/' + name);
            }
            return payload;
        } catch (DataException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new DataException("codec encode failed for " + domain + '/' + name, error);
        }
    }

    private T decode(String payload) {
        try {
            T value = codec.decode(payload);
            if (value == null) {
                throw new DataException("codec returned null for " + domain + '/' + name);
            }
            return value;
        } catch (DataException error) {
            throw error;
        } catch (RuntimeException error) {
            throw DataException.codecFailure(domain + "/" + name, payload.length(), error);
        }
    }

    /** 一次排队写操作的序号与类型；序号用于识别过期回调。 */
    private record Operation(long sequence, boolean delete) {
    }
}
