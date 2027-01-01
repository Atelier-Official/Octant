package cc.wecraft.octant.api;

import java.util.function.Consumer;

/**
 * 轻量同步事件总线。
 *
 * <p>只服务 Octant 模块之间的事件，不替代 Bukkit 事件系统；不提供优先级、
 * 取消或异步派发，避免在核心层复制一套复杂事件框架。</p>
 */
public interface OctantEventBus {

    /**
     * 订阅指定事件类型。监听器抛异常只记录，不影响其他监听器。
     */
    <T extends OctantEvent> EventSubscription listen(Class<T> type, Consumer<T> listener);

    /**
     * 同步派发事件，返回同一实例，便于链式读取结果。
     */
    <T extends OctantEvent> T call(T event);

    /**
     * 显式关闭订阅；通常直接用 {@link EventSubscription#close()}。
     */
    void unlisten(EventSubscription subscription);
}
