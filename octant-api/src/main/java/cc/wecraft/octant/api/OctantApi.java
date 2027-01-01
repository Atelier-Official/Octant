package cc.wecraft.octant.api;

import cc.wecraft.octant.api.command.CommandService;
import cc.wecraft.octant.api.platform.PlatformProfile;

/**
 * 下游插件看到的 Octant 根接口。
 *
 * <p>暴露模块注册表、能力总线、服务表、就绪门、调度器、事件总线、统一命令
 * 管理器与平台画像，不把内核内部实现、加载器细节或 Paper 服务端对象泄漏给下游。
 * 这样 1.21 与 26.x 两条线可以共用同一份 API。</p>
 */
public interface OctantApi {

    /**
     * 公开 API 的语义版本；下游用它做启动期最低版本检查。
     */
    ApiVersion apiVersion();

    /**
     * 原始版本字符串，仅供日志与诊断；兼容判断请用 {@link #apiVersion()}。
     */
    String version();

    /**
     * 当前服务端与构件的只读平台画像。
     */
    PlatformProfile platform();

    /**
     * 模块注册表：查询模块状态、依赖顺序。
     */
    ModuleRegistry modules();

    /**
     * 能力总线：模块级功能位。
     */
    CapabilityBus capabilities();

    /**
     * 服务表：具体接口实现。
     */
    ServiceRegistry services();

    /**
     * 就绪门：模块启用后触发下游回调。
     */
    ReadinessGate readiness();

    /**
     * 调度器：统一 tick 语义，屏蔽 Bukkit/Paper 调度实现。
     */
    OctantScheduler scheduler();

    /**
     * Octant 模块内部事件总线。
     */
    OctantEventBus events();

    /**
     * 统一命令注册管理器：注册、补全、菜单、分页与主题化输出。
     */
    CommandService commands();

    /**
     * 便捷判断：某能力是否已经发布。
     */
    default boolean isReady(Capability capability) {
        return capabilities().has(capability);
    }
}
