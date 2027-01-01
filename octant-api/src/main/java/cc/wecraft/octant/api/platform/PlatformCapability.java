package cc.wecraft.octant.api.platform;

/**
 * 平台侧可选功能位。
 *
 * <p>与 {@code Capability} 区分：{@code Capability} 表示某个模块或服务是否
 * 已经发布；本枚举表示当前平台线上该功能是否经过验证、可以安全用于生产。
 * 下游应在启动期按位决定可选功能，而不是自己比较服务端版本字符串。</p>
 *
 * <p>1.3.0 发布 {@link #CORE}、{@link #ATTRIBUTE_APPLY} 与 {@link #ITEM_MODEL}；
 * {@link #NATIVE_DIALOG} 与 {@link #DISPLAY_INTERPOLATION} 是为后续平台适配
 * 预留的显式关闭位，当前恒为 {@code false}，下游可据此打印“已关闭”日志。</p>
 */
public enum PlatformCapability {

    /** 核心生命周期、模块注册、配置与数据读写；所有受支持平台线都应为 true。 */
    CORE("core"),

    /**
     * 允许通过 {@code AttributeService} 写原生属性。
     *
     * <p>只在已声明支持的版本线且 {@code PlatformProfile.compatible() == false}
     * 时发布；未知 26.x 小版本会关闭该位，属性读取与服务查询仍可用。</p>
     */
    ATTRIBUTE_APPLY("attribute_apply"),

    /**
     * 运行期服务端提供 {@code ItemMeta#setItemModel(NamespacedKey)}，可写入
     * 资源包 {@code item_model} 组件。
     *
     * <p>按方法存在性发布，不受 26.x compat 模式影响；1.21.11 与 26.3 四端
     * 预期为 true，缺少该方法的旧平台为 false。</p>
     */
    ITEM_MODEL("item_model"),

    /** 原生对话框菜单；当前未实现，恒为 false。 */
    NATIVE_DIALOG("native_dialog"),

    /** 展示实体插值；当前未实现，恒为 false。 */
    DISPLAY_INTERPOLATION("display_interpolation");

    private final String id;

    PlatformCapability(String id) {
        this.id = id;
    }

    /** 稳定的小写标识，适合日志、配置与跨插件诊断。 */
    public String id() {
        return id;
    }
}
