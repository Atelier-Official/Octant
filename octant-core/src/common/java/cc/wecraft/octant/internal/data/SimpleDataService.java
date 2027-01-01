package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.data.DataStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * data 模块的默认实现。
 *
 * <p>P1 采用“缓存写 + 单线程异步落盘”的保守模型：读在缓存命中时是主线程
 * 安全的，写永远先改缓存再排队，避免主线程被 JDBC 阻塞。SQLite 用单连接；
 * MySQL 用固定大小连接池。两者共享同一套仓储契约、写队列与 flush 屏障。</p>
 *
 * <p>为什么不用连接池覆盖 SQLite：SQLite 的写并发本身由数据库文件锁串行化，
 * 单连接足以覆盖默认场景；MySQL 才需要池，因为连接建立成本和网络抖动都更高。</p>
 */
public final class SimpleDataService implements DataService {

    /** 单写线程一次事务最多合并的写/删操作数；防止一批持锁/占内存过大。 */
    static final int WRITE_BATCH_SIZE = 512;

    private final Logger logger;
    private final DataStorage storage;
    private final int cacheMaxEntries;
    private final DataThreadGuard threadGuard;
    private final ExecutorService writer;
    private volatile Thread writerThread;
    private final ConcurrentLinkedQueue<QueuedWrite> writeQueue = new ConcurrentLinkedQueue<>();
    private final Map<String, SimpleDataStore> stores = new ConcurrentHashMap<>();
    private final Map<String, DomainWrites> domainWrites = new ConcurrentHashMap<>();
    private final AtomicReference<Throwable> lastFailure = new AtomicReference<>();
    private volatile boolean closed;

    /**
     * 离线工具/旧调用兼容构造：不注入判定器时按主线程放行；服务端模块使用
     * {@link #SimpleDataService(Logger, java.nio.file.Path, ConfigFile, BooleanSupplier)}
     * 注入真实的主线程判断。
     */
    public SimpleDataService(Logger logger, java.nio.file.Path dataFolder, ConfigFile config) {
        this(logger, dataFolder, config, () -> true);
    }

    /**
     * 测试/离线工具入口：允许注入主线程判定器，验证 warn/strict 行为。
     */
    public SimpleDataService(Logger logger, java.nio.file.Path dataFolder, ConfigFile config,
                             BooleanSupplier primaryThreadCheck) {
        this.logger = Objects.requireNonNull(logger, "logger");
        Objects.requireNonNull(primaryThreadCheck, "primaryThreadCheck");
        DataThreadGuard.Mode threadCheck = DataThreadGuard.parse(config.getString("thread-check", "warn"));
        this.threadGuard = new DataThreadGuard(threadCheck, primaryThreadCheck, logger);
        this.cacheMaxEntries = readCacheLimit(config);
        String storageType = config.getString("storage", "sqlite").trim();
        DataStorage created;
        if ("sqlite".equalsIgnoreCase(storageType)) {
            created = new SqliteStorage(dataFolder, config);
        } else if ("mysql".equalsIgnoreCase(storageType)) {
            created = new MySqlStorage(config);
        } else {
            throw new DataException("storage must be sqlite or mysql, got " + storageType);
        }

        try {
            created.migrate();
        } catch (RuntimeException error) {
            try {
                created.close();
            } catch (RuntimeException closeError) {
                error.addSuppressed(closeError);
            }
            throw error;
        }
        this.storage = created;

        // 写线程必须可命名且为守护线程：Paper 关闭时不应被一个卡住的写任务拖住。
        this.writer = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "Octant-Data-Writer");
            thread.setDaemon(true);
            this.writerThread = thread;
            return thread;
        });
        logger.info("Data storage ready: " + storage.description());
        logger.info("Data cache: max-entries=" + (cacheMaxEntries <= 0 ? "unbounded" : cacheMaxEntries));
        logger.info("Data thread-check: " + threadCheck.id()
                + " (repository calls must run on the primary server thread)");
    }

    /**
     * 测试入口：注入自定义存储实现，验证批量写线程的合并顺序、失败传播与
     * flush 屏障；生产路径仍由上面的构造器按配置创建 SQLite/MySQL 存储。
     */
    SimpleDataService(Logger logger, DataStorage storage, int cacheMaxEntries, DataThreadGuard threadGuard) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.cacheMaxEntries = cacheMaxEntries;
        this.threadGuard = Objects.requireNonNull(threadGuard, "threadGuard");
        this.writer = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "Octant-Data-Writer");
            thread.setDaemon(true);
            this.writerThread = thread;
            return thread;
        });
    }

    @Override
    public DataStore store(DataDomain domain) {
        ensureOpen();
        threadGuard.check("store", domain, "*");
        return stores.computeIfAbsent(domain.namespace(),
                ignored -> new SimpleDataStore(this, domain));
    }

    @Override
    public void flush() {
        if (closed) {
            return;
        }
        // 在写线程里调用 flush 会自己等自己；此时任务本来就已按顺序执行，直接返回。
        if (Thread.currentThread() == writerThread) {
            return;
        }
        Future<?> barrier;
        try {
            barrier = writer.submit(() -> {
            });
        } catch (RejectedExecutionException error) {
            throw new DataException("data write queue is closed", error);
        }
        try {
            barrier.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new DataException("interrupted while flushing data", error);
        } catch (ExecutionException | TimeoutException error) {
            throw new DataException("failed to flush data", error);
        }
        Throwable failure = lastFailure.getAndSet(null);
        if (failure != null) {
            throw new DataException("one or more data writes failed", failure);
        }
    }

    /**
     * 等待某个数据域已提交的写操作完成。
     *
     * <p>单写线程仍按全局 FIFO 执行，但这里只等待本域的计数，不等待其他域。
     * 计数在提交任务前递增、在任务 finally 中递减；flush 只等待调用时已经
     * 计入的写，调用后新提交的写不保证在内。</p>
     */
    void flush(DataDomain domain) {
        ensureOpen();
        if (Thread.currentThread() == writerThread) {
            return;
        }
        DomainWrites writes = domainWrites.get(domain.namespace());
        if (writes == null) {
            return;
        }
        long timeoutNanos = TimeUnit.SECONDS.toNanos(30);
        long deadline = System.nanoTime() + timeoutNanos;
        synchronized (writes) {
            while (writes.pending > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new DataException("timed out flushing data domain " + domain);
                }
                try {
                    writes.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new DataException("interrupted while flushing data domain " + domain, error);
                }
            }
            Throwable failure = writes.failure;
            writes.failure = null;
            if (failure != null) {
                throw new DataException("one or more data writes failed in domain " + domain, failure);
            }
        }
    }

    @Override
    public void migrate() {
        ensureOpen();
        storage.migrate();
    }

    Optional<String> readEntry(DataDomain domain, String repository, String entryId) {
        return storage.readEntry(domain, repository, entryId);
    }

    java.util.List<Row> readRepository(DataDomain domain, String repository) {
        return storage.readRepository(domain, repository);
    }

    void writeEntry(DataDomain domain, String repository, String entryId, String payload) {
        writeEntry(domain, repository, entryId, payload, null);
    }

    void writeEntry(DataDomain domain, String repository, String entryId, String payload,
                    Runnable onComplete) {
        submitWrite(domain, DataStorage.WriteOperation.put(domain, repository, entryId, payload), onComplete);
    }

    void deleteEntry(DataDomain domain, String repository, String entryId) {
        deleteEntry(domain, repository, entryId, null);
    }

    void deleteEntry(DataDomain domain, String repository, String entryId, Runnable onComplete) {
        submitWrite(domain, DataStorage.WriteOperation.remove(domain, repository, entryId), onComplete);
    }

    private void submitWrite(DataDomain domain, DataStorage.WriteOperation operation, Runnable onComplete) {
        ensureOpen();
        DomainWrites writes = domainWrites.computeIfAbsent(domain.namespace(), ignored -> new DomainWrites());
        synchronized (writes) {
            writes.pending++;
        }
        QueuedWrite queued = new QueuedWrite(writes, operation, onComplete);
        writeQueue.add(queued);
        try {
            // 每个写任务仍向单线程执行器提交一次 drain：即使多个 drain 任务被
            // 排队，第一个运行的 drain 会把当时队列里所有待写操作按批（每批
            // WRITE_BATCH_SIZE 条）合并落盘，其余的 drain 看到空队列立即返回。
            // flush 屏障提交在所有 drain 之后，FIFO 保证屏障不会越过未写的操作。
            writer.execute(this::drainWriteQueue);
        } catch (RejectedExecutionException error) {
            if (writeQueue.remove(queued)) {
                synchronized (writes) {
                    writes.pending--;
                    if (writes.pending == 0) {
                        writes.notifyAll();
                    }
                }
            }
            throw new DataException("data write queue is closed", error);
        }
    }

    /**
     * 写线程唯一入口：排空队列，每批调用一次 {@code storage.writeBatch}。
     * 批次失败时整批回滚并逐个任务标记失败，行为与逐条失败一致：不中断
     * 后续批次，flush 汇总抛出，缓存回调仍会清理 pending 状态。
     */
    private void drainWriteQueue() {
        while (true) {
            List<QueuedWrite> batch = new ArrayList<>(WRITE_BATCH_SIZE);
            QueuedWrite first = writeQueue.poll();
            if (first == null) {
                return;
            }
            batch.add(first);
            while (batch.size() < WRITE_BATCH_SIZE) {
                QueuedWrite next = writeQueue.poll();
                if (next == null) {
                    break;
                }
                batch.add(next);
            }
            List<DataStorage.WriteOperation> operations = new ArrayList<>(batch.size());
            for (QueuedWrite queued : batch) {
                operations.add(queued.operation());
            }
            Throwable failure = null;
            try {
                storage.writeBatch(operations);
            } catch (Throwable error) {
                failure = error;
            }
            completeBatch(batch, failure);
        }
    }

    private void completeBatch(List<QueuedWrite> batch, Throwable error) {
        if (error != null) {
            // 异步写失败不能静默：缓存仍会读到新值，flush 会把错误抛给关服路径。
            lastFailure.compareAndSet(null, error);
            logger.log(Level.SEVERE, "Data write failed (batch=" + batch.size() + ")", error);
            for (QueuedWrite queued : batch) {
                synchronized (queued.writes()) {
                    queued.writes().failure = error;
                }
            }
        }
        // 先释放所有域计数，再跑缓存回调：回调会拿仓储锁，若在持有
        // writes 监视器时去拿锁，会与“持仓储锁提交写任务”的调用方死锁。
        for (QueuedWrite queued : batch) {
            synchronized (queued.writes()) {
                queued.writes().pending--;
                if (queued.writes().pending == 0) {
                    queued.writes().notifyAll();
                }
            }
        }
        for (QueuedWrite queued : batch) {
            if (queued.onComplete() == null) {
                continue;
            }
            try {
                queued.onComplete().run();
            } catch (Throwable callbackError) {
                logger.log(Level.WARNING, "Data cache maintenance failed", callbackError);
            }
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new DataException("data service is closed");
        }
    }

    /** 供 data 模块在 onDisable 调用；API 不暴露 close，避免下游提前关掉共享服务。 */
    public void close() {
        if (closed) {
            return;
        }
        try {
            flush();
        } catch (DataException error) {
            logger.log(Level.WARNING, "Data flush before close failed", error);
        }
        closed = true;
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) {
                logger.warning("Data writer did not terminate within 10s");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        try {
            storage.close();
        } catch (RuntimeException error) {
            logger.log(Level.WARNING, "Failed to close data storage", error);
        }
    }

    /** 诊断与日志用：当前存储的绝对路径或 MySQL 连接描述。 */
    public String description() {
        return storage.description();
    }

    /**
     * 诊断用：缓存上限与各仓储当前的缓存条目数。
     *
     * <p>只读快照，不触发 flush；数字用于观察淘汰是否生效，不作为业务判断
     * 依据。没有上限时输出 {@code max=unbounded}。</p>
     */
    public String cacheSummary() {
        StringBuilder summary = new StringBuilder("max=")
                .append(cacheMaxEntries <= 0 ? "unbounded" : Integer.toString(cacheMaxEntries));
        for (SimpleDataStore store : stores.values()) {
            String detail = store.cacheSummary();
            if (!detail.isEmpty()) {
                summary.append(", ").append(detail);
            }
        }
        return summary.toString();
    }

    Logger logger() {
        return logger;
    }

    DataThreadGuard threadGuard() {
        return threadGuard;
    }

    int cacheMaxEntries() {
        return cacheMaxEntries;
    }

    private static int readCacheLimit(ConfigFile config) {
        int limit = config.getInt("cache.max-entries", 1024);
        if (limit < 0) {
            throw new DataException("cache.max-entries must be >= 0, got " + limit);
        }
        return limit;
    }

    /** 一次仓储查询的原始行；只在 internal.data 包内传递。 */
    record Row(String id, String payload) {
    }

    /** 单域写计数与失败；所有读写都在对象监视器上同步。 */
    private static final class DomainWrites {
        private int pending;
        private Throwable failure;
    }

    /** 队列中的一次写/删操作及完成回调。 */
    private record QueuedWrite(DomainWrites writes, DataStorage.WriteOperation operation,
                               Runnable onComplete) {
    }
}
