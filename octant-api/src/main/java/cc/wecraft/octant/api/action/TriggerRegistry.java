package cc.wecraft.octant.api.action;

import java.util.Set;

/** 触发器开关表；具体监听器由 action 模块注册。 */
public interface TriggerRegistry {

    /** 已配置的全部触发器类型。 */
    Set<String> types();

    /** 该触发器是否启用。 */
    boolean enabled(String type);

    /**
     * 是否为下游注册的自定义触发器。
     *
     * <p>默认实现返回 {@code false}，方便旧实现继续编译。</p>
     */
    default boolean custom(String type) {
        return false;
    }
}
