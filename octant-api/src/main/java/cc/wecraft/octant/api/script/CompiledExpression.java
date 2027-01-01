package cc.wecraft.octant.api.script;

/**
 * 已编译表达式；线程安全，可重复求值。
 *
 * <p>由 {@link ExpressionEngine#compile(String)} 返回并受引擎编译缓存管理；
 * 每次 {@link #evaluate(ExpressionContext)} 的步数计数与超时预算独立。</p>
 */
public interface CompiledExpression {

    /** 归一化后的源文本（首尾空白已去除）。 */
    String source();

    /**
     * 以给定上下文求值。
     *
     * @param context 变量上下文；{@code null} 等价于空上下文
     * @throws ExpressionException 变量缺失、类型不符、超限或超时
     */
    ExpressionValue evaluate(ExpressionContext context);
}
