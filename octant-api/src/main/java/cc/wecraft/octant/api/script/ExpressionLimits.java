package cc.wecraft.octant.api.script;

/**
 * 表达式求值限额。
 *
 * @param maxLength     单条表达式最大字符数（1..4096）
 * @param maxSteps      单次求值最多访问的 AST 节点数（步数上限）
 * @param maxDepth      括号/函数/一元运算的最大嵌套深度
 * @param timeoutMillis 单次求值软超时（毫秒）
 * @param cacheSize     已编译表达式缓存条数，0 表示不缓存
 */
public record ExpressionLimits(
        int maxLength,
        int maxSteps,
        int maxDepth,
        int timeoutMillis,
        int cacheSize
) {

    public ExpressionLimits {
        if (maxLength < 1) {
            throw new IllegalArgumentException("maxLength must be >= 1");
        }
        if (maxSteps < 1) {
            throw new IllegalArgumentException("maxSteps must be >= 1");
        }
        if (maxDepth < 1) {
            throw new IllegalArgumentException("maxDepth must be >= 1");
        }
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("timeoutMillis must be >= 1");
        }
        if (cacheSize < 0) {
            throw new IllegalArgumentException("cacheSize must be >= 0");
        }
    }

    /** 默认限额：长度 512、步数 128、深度 16、超时 5ms、缓存 256。 */
    public static ExpressionLimits defaults() {
        return new ExpressionLimits(512, 128, 16, 5, 256);
    }
}
