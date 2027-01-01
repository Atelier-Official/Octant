package cc.wecraft.octant.api;

/**
 * 调度器外观。
 *
 * <p>所有时间单位都是 tick（1/20 秒），与 Paper 调度器一致。异步任务禁止
 * 触碰 Bukkit 世界/实体 API，这一点由调用方负责。</p>
 */
public interface OctantScheduler {

    /** 主线程立即执行。 */
    OctantTask sync(Runnable task);

    /** 异步线程立即执行。 */
    OctantTask async(Runnable task);

    /** 主线程延迟执行。 */
    OctantTask delay(long delayTicks, Runnable task);

    /** 主线程周期执行。 */
    OctantTask timer(long delayTicks, long periodTicks, Runnable task);

    /** 取消本调度器登记的全部任务，用于插件禁用。 */
    void cancelAll();
}
