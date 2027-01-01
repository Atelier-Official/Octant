package cc.wecraft.octant.api.animation;

/**
 * 粒子预设参数类型。
 */
public enum ParticleParameterKind {
    /** 整数，默认值与覆盖值都必须是范围内的整数。 */
    INTEGER,
    /** 有限小数，范围由参数 schema 的 {@code min}/{@code max} 限定。 */
    NUMBER,
    /** 原版粒子键名，小写 snake_case，例如 {@code flame}、{@code end_rod}。 */
    PARTICLE
}
