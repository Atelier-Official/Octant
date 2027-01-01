package cc.wecraft.octant.api;

/**
 * 一次调度任务的句柄。
 *
 * <p>API 不暴露 BukkitTask，避免下游把实现细节写进业务代码；取消失败
 * （例如任务已结束）不应抛异常。</p>
 */
public interface OctantTask {

    /** 取消任务；重复取消必须幂等。 */
    void cancel();

    boolean isCancelled();

    /** 任务是否已经执行完毕或被取消。 */
    boolean isDone();
}
