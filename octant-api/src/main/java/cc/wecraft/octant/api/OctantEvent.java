package cc.wecraft.octant.api;

/**
 * Octant 内部事件基类。
 *
 * <p>它只承载“谁触发、何时触发”两个通用字段；业务事件继承它并自带不可变
 * 数据。事件总线同步派发，监听器不得阻塞主线程。</p>
 */
public abstract class OctantEvent {

    private final String cause;
    private final long timestamp;

    protected OctantEvent(String cause) {
        this.cause = cause == null || cause.isBlank() ? "unknown" : cause;
        this.timestamp = System.currentTimeMillis();
    }

    /** 触发来源，例如模块 ID、命令名或下游插件名。 */
    public final String cause() {
        return cause;
    }

    /** 事件创建时间（毫秒）。 */
    public final long timestamp() {
        return timestamp;
    }
}
