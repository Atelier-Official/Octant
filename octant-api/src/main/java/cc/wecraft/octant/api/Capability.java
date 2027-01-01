package cc.wecraft.octant.api;

/**
 * 能力位。
 *
 * <p>下游插件不应该通过“模块名 + 反射”判断功能是否可用，而应该询问
 * {@link CapabilityBus#has(Capability)}。这样模块内部可以替换实现、
 * 拆分或合并，只要能力位不变，调用方就不受影响。</p>
 *
 * <p>命名空间按功能域划分：大部分项对应 Octant 模块；COMMAND 是内核提供的
 * 命令基础设施位；PLATFORM 前缀是版本线；BRIDGE 前缀是对接其他插件时暴露的
 * 适配位，不属于核心能力。</p>
 */
public enum Capability {

    /** 内核自身已启动。 */
    KERNEL,

    /** 统一命令注册、补全与菜单服务。 */
    COMMAND,

    /** 配置加载与热重载。 */
    CONFIG,

    /** 数据访问与事务。 */
    DATA,

    /** 文本解析与渲染。 */
    TEXT,

    /** 声明式动作管线。 */
    ACTION,

    /** GUI 与菜单。 */
    UI,

    /** 物品构建与来源。 */
    ITEM,

    /** 数据包生成、安装与状态查询。 */
    DATAPACK,

    /** 资源包构建与模型编号分配。 */
    RESOURCEPACK,

    /** 属性与公式。 */
    STAT,

    /** 原生属性注册表桥接：生命上限、移动速度等受控写入。 */
    ATTRIBUTE,

    /** 统一经济门面：Vault / PlayerPoints 适配与降级。 */
    ECONOMY,

    /** 制作/配方。 */
    CRAFT,

    /** 通用资源事务：账本与一次性票据。 */
    TX,

    /** 主线程读条：进度、串行键、取消与终态事件。 */
    WORK,

    /** 读条跨重启恢复视图。 */
    WORK_RECOVERY,

    /** 展示层双后端。 */
    DISPLAY,

    /** 轻量表达式与脚本桥。 */
    SCRIPT,

    /** 动画/表现层。 */
    ANIMATION,

    /** 当前构件运行在 1.21 线。 */
    PLATFORM_V121,

    /** 当前构件运行在 26.x 线。 */
    PLATFORM_V26,

    /** 已发布只读平台画像（{@link OctantApi#platform()}）。 */
    PLATFORM_PROFILE,

    /** 预留：第三方经济桥接的诊断位；统一经济能力见 {@link #ECONOMY}。 */
    BRIDGE_ECONOMY,

    /** 占位符插件适配位。 */
    BRIDGE_PLACEHOLDER,

    /** 外部物品源适配位。 */
    BRIDGE_ITEM
}
