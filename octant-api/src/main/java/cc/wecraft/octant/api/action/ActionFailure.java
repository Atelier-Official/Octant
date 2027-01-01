package cc.wecraft.octant.api.action;

/**
 * 动作管线被拦截或执行失败时的稳定分类。
 *
 * <p>下游只需要根据这个枚举决定提示文案，不需要解析内部异常。新增值时
 * 应保持向后兼容：旧代码至少能落到 {@link #INTERNAL}。</p>
 */
public enum ActionFailure {

    /** 没有失败。 */
    NONE,

    /** 技能定义本身不合法，编译器已拒绝。 */
    INVALID_CONFIG,

    /** 动作模块尚未就绪或当前线程不能执行。 */
    NOT_READY,

    /** 释放者没有技能权限。 */
    PERMISSION,

    /** 冷却尚未结束。 */
    COOLDOWN,

    /** 能量不足。 */
    ENERGY,

    /** 目标选择结果为空，且技能没有声明允许空目标。 */
    TARGET_MISSING,

    /** 某个阶段执行失败，且该阶段没有开启 continue-on-error。 */
    STAGE_FAILED,

    /** 执行被取消，例如释放者离线或世界已卸载。 */
    CANCELLED,

    /** 未归类的内部错误。 */
    INTERNAL,

    /** require 阶段条件不成立，后续管线主动中止（不是异常错误）。 */
    REQUIREMENT_NOT_MET
}
