package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bukkit 调度器的薄包装。
 *
 * <p>保留 tick 语义，不做时间单位换算；任务句柄自行记录完成状态，因为
 * BukkitTask 没有 isDone()。周期任务只有在取消或插件禁用后才算结束。</p>
 */
public final class BukkitScheduler implements OctantScheduler {

    private final Plugin plugin;
    private final Set<BukkitTaskHandle> handles = ConcurrentHashMap.newKeySet();

    public BukkitScheduler(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public OctantTask sync(Runnable task) {
        return submit(false, 0L, 0L, task);
    }

    @Override
    public OctantTask async(Runnable task) {
        BukkitTaskHandle handle = new BukkitTaskHandle(task, false);
        handles.add(handle);
        handle.attach(plugin.getServer().getScheduler().runTaskAsynchronously(plugin, handle));
        return handle;
    }

    @Override
    public OctantTask delay(long delayTicks, Runnable task) {
        if (delayTicks < 0) {
            throw new IllegalArgumentException("delayTicks must be >= 0");
        }
        return submit(false, delayTicks, 0L, task);
    }

    @Override
    public OctantTask timer(long delayTicks, long periodTicks, Runnable task) {
        if (delayTicks < 0 || periodTicks <= 0) {
            throw new IllegalArgumentException("delayTicks >= 0 and periodTicks > 0 required");
        }
        return submit(true, delayTicks, periodTicks, task);
    }

    @Override
    public void cancelAll() {
        for (BukkitTaskHandle handle : handles) {
            handle.cancel();
        }
        handles.clear();
    }

    private OctantTask submit(boolean repeating, long delayTicks, long periodTicks, Runnable task) {
        BukkitTaskHandle handle = new BukkitTaskHandle(task, repeating);
        handles.add(handle);
        if (repeating) {
            handle.attach(plugin.getServer().getScheduler()
                    .runTaskTimer(plugin, handle, delayTicks, periodTicks));
        } else if (delayTicks > 0) {
            handle.attach(plugin.getServer().getScheduler()
                    .runTaskLater(plugin, handle, delayTicks));
        } else {
            handle.attach(plugin.getServer().getScheduler().runTask(plugin, handle));
        }
        return handle;
    }

    /**
     * 任务句柄同时实现 Runnable，便于在包装层维护完成状态。
     */
    private final class BukkitTaskHandle implements OctantTask, Runnable {

        private final Runnable delegate;
        private final boolean repeating;
        private final AtomicBoolean done = new AtomicBoolean();
        private volatile BukkitTask task;

        private BukkitTaskHandle(Runnable delegate, boolean repeating) {
            this.delegate = delegate;
            this.repeating = repeating;
        }

        private void attach(BukkitTask task) {
            this.task = task;
        }

        @Override
        public void run() {
            try {
                delegate.run();
            } finally {
                if (!repeating) {
                    done.set(true);
                    handles.remove(this);
                }
            }
        }

        @Override
        public void cancel() {
            done.set(true);
            handles.remove(this);
            BukkitTask current = task;
            if (current != null) {
                current.cancel();
            }
        }

        @Override
        public boolean isCancelled() {
            BukkitTask current = task;
            return done.get() || (current != null && current.isCancelled());
        }

        @Override
        public boolean isDone() {
            return isCancelled() || !plugin.isEnabled();
        }
    }
}
