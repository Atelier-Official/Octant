package cc.wecraft.octant.api.script;

import java.util.Set;

/**
 * 表达式引擎服务（{@link cc.wecraft.octant.api.Capability#SCRIPT}）。
 *
 * <p>实现只做纯计算：不加载任意脚本文件、不提供反射与文件访问、不读取
 * Bukkit 状态。变量白名单在模块配置 {@code modules/script.yml} 的
 * {@code variables.whitelist} 中声明，未列入白名单的标识符在编译期即被拒绝。</p>
 */
public interface ExpressionEngine {

    /**
     * 编译表达式（命中缓存时返回同一实例）。
     *
     * @throws ExpressionException 语法错误、未知变量/函数、超过长度或深度上限
     */
    CompiledExpression compile(String source);

    /**
     * 编译并求值；等价于 {@code compile(source).evaluate(context)}。
     *
     * @throws ExpressionException 编译或求值失败
     */
    default ExpressionValue evaluate(String source, ExpressionContext context) {
        return compile(source).evaluate(context);
    }

    /**
     * 以“必须是布尔值”的口径求值条件表达式。
     *
     * @throws ExpressionException 求值失败，或结果不是布尔值（{@code SCRIPT_TYPE}）
     */
    default boolean test(String source, ExpressionContext context) {
        ExpressionValue value = evaluate(source, context);
        if (!value.isBoolean()) {
            throw new ExpressionException("SCRIPT_TYPE", 0,
                    "条件表达式必须返回布尔值，实际为 " + value.kind() + "（可写成比较式，例如 " + source.trim() + " > 0）");
        }
        return value.asBoolean();
    }

    /** 白名单变量名（不可变、按字典序）。 */
    Set<String> variables();

    /** 内置函数名（不可变、按字典序）。 */
    Set<String> functions();

    /** 当前生效的求值限额。 */
    ExpressionLimits limits();
}
