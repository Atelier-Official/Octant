package cc.wecraft.octant.internal.action;

/**
 * 编译期脚本表达式校验钩子。
 *
 * <p>由 action 模块按需查询 script 服务后传入编译器：script 模块未启用时
 * {@link #available()} 为 {@code false}，含 {@code require}/{@code condition}/
 * {@code set-var} 阶段的技能会得到 ACT014 诊断；启用时调用 {@link #validate(String)}
 * 校验表达式（ACT015），并对 {@code set-var} 调用 {@link #validateWriteTarget(String)}
 * 校验写入目标（ACT016）。</p>
 */
public interface RequireCondition {

    /** script 模块是否可用。 */
    boolean available();

    /**
     * 校验表达式。
     *
     * @return {@code null} 表示表达式可编译；否则为 {@code CODE @位置 消息} 格式的错误说明
     */
    String validate(String condition);

    /**
     * 校验 {@code set-var} 的目标变量是否可写：必须在白名单内，且不能是只读内置变量。
     *
     * @return {@code null} 表示可写；否则为带稳定错误码前缀的说明
     */
    default String validateWriteTarget(String name) {
        return "SCRIPT_DISABLED script 模块未启用";
    }
}
