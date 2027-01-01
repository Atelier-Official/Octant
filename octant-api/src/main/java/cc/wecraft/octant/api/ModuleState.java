package cc.wecraft.octant.api;

/**
 * 模块生命周期状态。
 *
 * <p>状态只增不减地反映内核当前掌握的事实；下游判断“能否使用某能力”
 * 应优先看 {@link CapabilityBus} 的能力位，而不是猜模块状态。</p>
 */
public enum ModuleState {

    /** 已注册，但尚未进入加载流程。 */
    REGISTERED,

    /** 正在执行 onLoad/onEnable；此阶段失败会进入 FAILED。 */
    LOADING,

    /** 加载成功，能力已发布，下游可以使用。 */
    ENABLED,

    /** 启动期抛异常；内核继续启动其他模块，仅记录诊断。 */
    FAILED,

    /** 主动关闭或 reload 前的过渡状态。 */
    DISABLED
}
