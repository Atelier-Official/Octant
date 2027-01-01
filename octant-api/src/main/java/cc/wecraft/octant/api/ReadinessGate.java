package cc.wecraft.octant.api;

/**
 * 模块就绪门。
 *
 * <p>启动期下游插件往往不能假设某个模块已经启用。它可以把回调交给就绪门：
 * 模块已就绪则立即执行，否则排队；模块失败时回调不执行，调用方可通过
 * {@link #failure(ModuleId)} 拿到失败原因。</p>
 *
 * <p>实现必须线程安全；注册回调可能发生在异步线程，完成通知发生在主线程。</p>
 */
public interface ReadinessGate {

    /** 模块是否已完成启用。 */
    boolean isOpen(ModuleId id);

    /** 模块失败原因；未失败返回 null。 */
    Throwable failure(ModuleId id);

    /** 标记模块就绪，并执行排队回调。重复调用应幂等。 */
    void complete(ModuleId id);

    /** 标记模块失败；排队回调丢弃，避免在半初始化状态继续执行。 */
    void fail(ModuleId id, Throwable cause);

    /**
     * 模块就绪后执行一次；已就绪则当前线程立即执行。
     * 模块已失败时不再执行，避免调用方在缺失服务时继续运行。
     */
    void whenReady(ModuleId id, Runnable action);
}
