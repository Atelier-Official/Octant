package cc.wecraft.octant.bench;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;

/**
 * 基准专用空调度器：只满足 {@code SimpleAnimationService} 的构造依赖。
 *
 * <p>动画基准只测纯函数求值 {@code evaluate(definition, tick)}，不调度任务、
 * 不启动线程、不触碰 Bukkit。</p>
 */
final class NoopScheduler implements OctantScheduler {

    private static final OctantTask DONE = new OctantTask() {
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
    };

    @Override
    public OctantTask sync(Runnable task) {
        return DONE;
    }

    @Override
    public OctantTask async(Runnable task) {
        return DONE;
    }

    @Override
    public OctantTask delay(long delayTicks, Runnable task) {
        return DONE;
    }

    @Override
    public OctantTask timer(long delayTicks, long periodTicks, Runnable task) {
        return DONE;
    }

    @Override
    public void cancelAll() {
    }
}
