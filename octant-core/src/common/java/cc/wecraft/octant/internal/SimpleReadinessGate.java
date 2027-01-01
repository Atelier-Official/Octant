package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.ReadinessGate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 就绪门默认实现。
 *
 * <p>状态只有三种：未完成、就绪、失败。回调在锁外执行，避免监听器里再次
 * 调用就绪门造成死锁；单个回调异常只记录，不影响后续回调。</p>
 */
public final class SimpleReadinessGate implements ReadinessGate {

    private final Set<ModuleId> completed = new HashSet<>();
    private final Map<ModuleId, Throwable> failures = new HashMap<>();
    private final Map<ModuleId, List<Runnable>> waiting = new HashMap<>();

    @Override
    public synchronized boolean isOpen(ModuleId id) {
        return completed.contains(id);
    }

    @Override
    public synchronized Throwable failure(ModuleId id) {
        return failures.get(id);
    }

    @Override
    public void complete(ModuleId id) {
        Objects.requireNonNull(id, "id");
        List<Runnable> callbacks;
        synchronized (this) {
            if (!completed.add(id)) {
                return;
            }
            failures.remove(id);
            callbacks = waiting.remove(id);
        }
        runAll(id, callbacks);
    }

    @Override
    public void fail(ModuleId id, Throwable cause) {
        Objects.requireNonNull(id, "id");
        synchronized (this) {
            if (completed.contains(id)) {
                return;
            }
            failures.put(id, cause);
            // 失败后丢弃排队回调，避免下游在缺失服务时继续执行。
            waiting.remove(id);
        }
    }

    @Override
    public void whenReady(ModuleId id, Runnable action) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(action, "action");
        boolean runNow;
        synchronized (this) {
            if (completed.contains(id)) {
                runNow = true;
            } else if (failures.containsKey(id)) {
                return;
            } else {
                waiting.computeIfAbsent(id, ignored -> new ArrayList<>()).add(action);
                return;
            }
        }
        if (runNow) {
            safeRun(id, action);
        }
    }

    /** 测试与诊断用：当前排队回调数量。 */
    public synchronized int waitingCount(ModuleId id) {
        List<Runnable> callbacks = waiting.get(id);
        return callbacks == null ? 0 : callbacks.size();
    }

    private void runAll(ModuleId id, List<Runnable> callbacks) {
        if (callbacks == null || callbacks.isEmpty()) {
            return;
        }
        for (Runnable callback : callbacks) {
            safeRun(id, callback);
        }
    }

    private void safeRun(ModuleId id, Runnable callback) {
        try {
            callback.run();
        } catch (Throwable error) {
            System.err.println("[Octant] readiness callback failed for " + id + " -> " + error);
            error.printStackTrace(System.err);
        }
    }
}
