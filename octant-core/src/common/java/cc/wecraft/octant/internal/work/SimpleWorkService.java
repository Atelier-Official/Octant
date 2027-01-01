package cc.wecraft.octant.internal.work;

import cc.wecraft.octant.api.work.WorkException;
import cc.wecraft.octant.api.work.WorkReason;
import cc.wecraft.octant.api.work.WorkRecoveryService;
import cc.wecraft.octant.api.work.WorkService;
import cc.wecraft.octant.api.work.WorkSession;
import cc.wecraft.octant.api.work.WorkSessionFinishedEvent;
import cc.wecraft.octant.api.work.WorkSessionStartedEvent;
import cc.wecraft.octant.api.work.WorkSpec;
import cc.wecraft.octant.api.work.WorkState;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 主线程读条实现：固定间隔推进，完成/取消/失败时各发一次终态事件。
 *
 * <p>不持有任何业务资源，也不做结果判定；容量与串行键都在 begin 阶段拦截。
 * 事件在锁外同步触发，监听方抛异常不会破坏会话表。</p>
 */
public final class SimpleWorkService implements WorkService, WorkRecoveryService {

    private final JavaPlugin plugin;
    private final int maxActive;
    private final int tickInterval;
    private final WorkSessionStore store;
    private final int saveIntervalTicks;
    private final Map<UUID, Active> sessions = new LinkedHashMap<>();
    private final Map<String, UUID> serialKeys = new HashMap<>();
    private BukkitTask task;
    private boolean closed;
    private int ticksSinceSave;

    public SimpleWorkService(JavaPlugin plugin, int maxActive, int tickInterval,
                             WorkSessionStore store, int saveIntervalTicks) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        if (maxActive < 1) {
            throw new IllegalArgumentException("maxActive must be positive");
        }
        if (tickInterval < 1) {
            throw new IllegalArgumentException("tickInterval must be positive");
        }
        if (saveIntervalTicks < 1) {
            throw new IllegalArgumentException("saveIntervalTicks must be positive");
        }
        this.maxActive = maxActive;
        this.tickInterval = tickInterval;
        this.store = store;
        this.saveIntervalTicks = saveIntervalTicks;
    }

    /** 由模块在 onEnable 调用；先恢复持久会话，再启动推进任务。 */
    public void start() {
        requireMainThread();
        if (task != null) {
            return;
        }
        restore();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, tickInterval, tickInterval);
    }

    @Override
    public WorkSession begin(WorkSpec spec) {
        requireMainThread();
        Objects.requireNonNull(spec, "spec");
        WorkSession snapshot;
        synchronized (this) {
            requireOpen();
            if (sessions.size() >= maxActive) {
                throw new WorkException(WorkReason.CAPACITY_EXCEEDED,
                        "active work sessions reached " + maxActive);
            }
            if (spec.serialized()) {
                UUID existing = serialKeys.get(spec.serialKey());
                if (existing != null && sessions.containsKey(existing)) {
                    throw new WorkException(WorkReason.BUSY,
                            "serial key busy: " + spec.serialKey());
                }
            }
            Active active = new Active(UUID.randomUUID(), spec, System.currentTimeMillis(), 0, false);
            sessions.put(active.id, active);
            if (spec.serialized()) {
                serialKeys.put(spec.serialKey(), active.id);
            }
            snapshot = active.snapshot();
        }
        saveSessions();
        Bukkit.getPluginManager().callEvent(new WorkSessionStartedEvent(snapshot));
        return snapshot;
    }

    @Override
    public Optional<WorkSession> find(UUID sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        synchronized (this) {
            Active active = sessions.get(sessionId);
            return active == null ? Optional.empty() : Optional.of(active.snapshot());
        }
    }

    @Override
    public List<WorkSession> active() {
        synchronized (this) {
            List<WorkSession> snapshots = new ArrayList<>(sessions.size());
            for (Active active : sessions.values()) {
                snapshots.add(active.snapshot());
            }
            return List.copyOf(snapshots);
        }
    }

    @Override
    public Optional<WorkSession> activeAt(String serialKey) {
        if (serialKey == null || serialKey.isBlank()) {
            return Optional.empty();
        }
        synchronized (this) {
            UUID id = serialKeys.get(serialKey.trim());
            Active active = id == null ? null : sessions.get(id);
            return active == null ? Optional.empty() : Optional.of(active.snapshot());
        }
    }

    @Override
    public WorkSession cancel(UUID sessionId) {
        return cancel(sessionId, "");
    }

    @Override
    public WorkSession cancel(UUID sessionId, String reason) {
        return finish(sessionId, WorkState.CANCELLED, reason);
    }

    @Override
    public WorkSession fail(UUID sessionId, String reason) {
        return finish(sessionId, WorkState.FAILED, reason);
    }

    @Override
    public int size() {
        synchronized (this) {
            return sessions.size();
        }
    }

    @Override
    public List<WorkSession> recovered() {
        synchronized (this) {
            List<WorkSession> snapshots = new ArrayList<>();
            for (Active active : sessions.values()) {
                if (active.recovered) {
                    snapshots.add(active.snapshot());
                }
            }
            return List.copyOf(snapshots);
        }
    }

    @Override
    public int recoveredCount() {
        synchronized (this) {
            int count = 0;
            for (Active active : sessions.values()) {
                if (active.recovered) {
                    count++;
                }
            }
            return count;
        }
    }

    @Override
    public Optional<WorkSession> findRecovered(UUID sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        synchronized (this) {
            Active active = sessions.get(sessionId);
            return active == null || !active.recovered
                    ? Optional.empty()
                    : Optional.of(active.snapshot());
        }
    }

    /** 模块关闭时保存活跃会话并停止推进；不补发终态事件，下次启动恢复。 */
    public void shutdown() {
        saveSessions();
        synchronized (this) {
            closed = true;
            sessions.clear();
            serialKeys.clear();
        }
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void tick() {
        List<WorkSession> finished = new ArrayList<>();
        boolean dueSave;
        synchronized (this) {
            if (closed) {
                return;
            }
            for (Iterator<Active> iterator = sessions.values().iterator(); iterator.hasNext(); ) {
                Active active = iterator.next();
                active.elapsed += tickInterval;
                if (active.elapsed < active.spec.durationTicks()) {
                    continue;
                }
                iterator.remove();
                detach(active);
                active.state = WorkState.COMPLETED;
                finished.add(active.snapshot());
            }
            ticksSinceSave += tickInterval;
            dueSave = !finished.isEmpty() || ticksSinceSave >= saveIntervalTicks;
            if (dueSave) {
                ticksSinceSave = 0;
            }
        }
        if (dueSave) {
            saveSessions();
        }
        for (WorkSession session : finished) {
            Bukkit.getPluginManager().callEvent(new WorkSessionFinishedEvent(session, ""));
        }
    }

    private WorkSession finish(UUID sessionId, WorkState state, String reason) {
        requireMainThread();
        WorkSession snapshot;
        synchronized (this) {
            requireOpen();
            Active active = sessionId == null ? null : sessions.remove(sessionId);
            if (active == null) {
                throw new WorkException(WorkReason.UNKNOWN_SESSION,
                        "work session not found: " + sessionId);
            }
            detach(active);
            active.state = state;
            active.reason = reason;
            snapshot = active.snapshot();
        }
        saveSessions();
        Bukkit.getPluginManager().callEvent(new WorkSessionFinishedEvent(snapshot,
                reason == null ? "" : reason));
        return snapshot;
    }

    /** 启动时从存储恢复；同 ID 或同串行键的重复记录只保留第一条。 */
    private void restore() {
        if (store == null) {
            return;
        }
        List<WorkSessionStore.StoredSession> stored;
        try {
            stored = store.load();
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "Cannot load work sessions, starting empty", error);
            return;
        }
        synchronized (this) {
            for (WorkSessionStore.StoredSession entry : stored) {
                if (sessions.containsKey(entry.id())) {
                    continue;
                }
                if (entry.spec().serialized()) {
                    UUID existing = serialKeys.get(entry.spec().serialKey());
                    if (existing != null && sessions.containsKey(existing)) {
                        plugin.getLogger().warning("Work recovery skipped duplicate serial key "
                                + entry.spec().serialKey() + " for session " + entry.id());
                        continue;
                    }
                    serialKeys.put(entry.spec().serialKey(), entry.id());
                }
                sessions.put(entry.id(), new Active(entry.id(), entry.spec(),
                        entry.startedAtMillis(), entry.elapsedTicks(), true));
            }
        }
        if (!stored.isEmpty()) {
            plugin.getLogger().info("Work recovery restored " + recoveredCount()
                    + " session(s) from " + stored.size() + " record(s)");
        }
    }

    private void saveSessions() {
        saveSessions(snapshotStored());
    }

    private void saveSessions(Collection<WorkSessionStore.StoredSession> stored) {
        if (store == null) {
            return;
        }
        try {
            store.save(stored);
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.SEVERE, "Cannot save work sessions", error);
        }
    }

    private List<WorkSessionStore.StoredSession> snapshotStored() {
        synchronized (this) {
            List<WorkSessionStore.StoredSession> stored = new ArrayList<>(sessions.size());
            for (Active active : sessions.values()) {
                stored.add(new WorkSessionStore.StoredSession(active.id, active.spec,
                        active.elapsed, active.startedAt));
            }
            return stored;
        }
    }

    private void detach(Active active) {
        if (active.spec.serialized()) {
            serialKeys.remove(active.spec.serialKey(), active.id);
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new WorkException(WorkReason.ILLEGAL_STATE, "work module is closed");
        }
    }

    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new WorkException(WorkReason.ILLEGAL_STATE,
                    "work service must run on the Bukkit main thread");
        }
    }

    private static final class Active {

        private final UUID id;
        private final WorkSpec spec;
        private final long startedAt;
        private final boolean recovered;
        private int elapsed;
        private WorkState state = WorkState.RUNNING;
        private String reason = "";

        private Active(UUID id, WorkSpec spec, long startedAt, int elapsed, boolean recovered) {
            this.id = id;
            this.spec = spec;
            this.startedAt = startedAt;
            this.elapsed = elapsed;
            this.recovered = recovered;
        }

        private WorkSession snapshot() {
            return new WorkSession(id, spec, state, elapsed, startedAt);
        }
    }
}
