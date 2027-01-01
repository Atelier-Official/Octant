package cc.wecraft.octant.api.action;

import java.util.List;

/** 只读的阶段注册表；内置阶段在 action 模块启用时一次性登记。 */
public interface StageRegistry {

    /** 全部阶段描述，按类型字典序。 */
    List<StageDescriptor> descriptors();

    /** 是否存在该阶段。 */
    boolean supports(String type);

    /** 查找阶段描述。 */
    StageDescriptor find(String type);

    /**
     * 是否为下游注册的自定义阶段。
     *
     * <p>默认实现返回 {@code false}，方便旧实现继续编译；内置实现会区分内置与自定义。</p>
     */
    default boolean custom(String type) {
        return false;
    }

    /** 下游注册的自定义阶段描述，按类型字典序；没有时为空列表。 */
    default List<StageDescriptor> customDescriptors() {
        return List.of();
    }
}
