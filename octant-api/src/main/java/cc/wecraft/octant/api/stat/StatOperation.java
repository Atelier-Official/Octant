package cc.wecraft.octant.api.stat;

/**
 * 属性修饰符的计算方式。
 *
 * <p>计算顺序固定为：基础值 → 所有 {@link #ADD} 固定值 → 所有
 * {@link #PERCENT} 百分比 → 上下限裁剪。百分比以“基础值 + 固定值”为基数，
 * 多个百分比按加算合并，而不是逐个乘算，避免来源顺序影响最终结果。</p>
 */
public enum StatOperation {

    /** 固定值加减；直接加到基础值上。 */
    ADD,

    /** 百分比加减；数值 0.1 表示 +10%，-0.2 表示 -20%。 */
    PERCENT
}
