package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;

import java.util.ArrayList;
import java.util.List;

/**
 * 测试用确定性调度器：手动 {@link #advance(long)} 推进 tick，周期任务按固定
 * 周期运行，便于断言逐 tick 动画帧。
 */
final class ManualScheduler implements OctantScheduler {

    private long now;
    private final List<Scheduled> tasks = new ArrayList<>();

    @Override
    public OctantTask sync(Runnable task) {
        task.run();
        return new Completed();
    }

    @Override
    public OctantTask async(Runnable task) {
        task.run();
        return new Completed();
    }

    @Override
    public OctantTask delay(long delayTicks, Runnable task) {
        if (delayTicks < 0L) {
            throw new IllegalArgumentException("delayTicks must be >= 0");
        }
        Scheduled scheduled = new Scheduled(now + delayTicks, 0L, task, false);
        tasks.add(scheduled);
        return scheduled;
    }

    @Override
    public OctantTask timer(long delayTicks, long periodTicks, Runnable task) {
        if (delayTicks < 0L || periodTicks <= 0L) {
            throw new IllegalArgumentException("invalid timer arguments");
        }
        Scheduled scheduled = new Scheduled(now + delayTicks, periodTicks, task, true);
        tasks.add(scheduled);
        return scheduled;
    }

    @Override
    public void cancelAll() {
        for (Scheduled task : tasks) {
            task.cancel();
        }
        tasks.clear();
    }

    long now() {
        return now;
    }

    int pendingTasks() {
        int count = 0;
        for (Scheduled task : tasks) {
            if (!task.isDone()) {
                count++;
            }
        }
        return count;
    }

    void advance(long ticks) {
        for (long step = 0L; step < ticks; step++) {
            now++;
            List<Scheduled> due = new ArrayList<>();
            for (Scheduled task : tasks) {
                if (!task.isDone() && task.nextRun <= now) {
                    due.add(task);
                }
            }
            for (Scheduled task : due) {
                if (task.isDone()) {
                    continue;
                }
                if (task.periodic) {
                    task.nextRun += task.period;
                } else {
                    task.done = true;
                }
                task.runnable.run();
            }
            tasks.removeIf(OctantTask::isDone);
        }
    }

    private static final class Scheduled implements OctantTask {
        private long nextRun;
        private final long period;
        private final Runnable runnable;
        private final boolean periodic;
        private boolean cancelled;
        private boolean done;

        private Scheduled(long nextRun, long period, Runnable runnable, boolean periodic) {
            this.nextRun = nextRun;
            this.period = period;
            this.runnable = runnable;
            this.periodic = periodic;
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isDone() {
            return cancelled || done;
        }
    }

    private static final class Completed implements OctantTask {
        @Override
        public void cancel() {
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean isDone() {
            return true;
        }
    }
}
