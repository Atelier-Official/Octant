package cc.wecraft.octant.api.stat;

import java.util.Objects;

/**
 * 一个属性键的元数据：基础值、下限与上限。
 *
 * <p>业务插件在启用阶段注册定义；容器只保存“当前基础值”和运行时修饰符。
 * 上限裁剪发生在固定值与百分比都计算完之后，因此临时加成不会突破定义上限。</p>
 *
 * <p>默认定义为 {@code base=0}、无上下限；适合只需要一个数值容器的场景。
 * 所有数值必须是有限数，禁止 NaN/Infinity 进入属性计算。</p>
 */
public record StatDefinition(StatKey key, double base, double min, double max) {

    public StatDefinition {
        key = Objects.requireNonNull(key, "key");
        base = finite(base, "base");
        min = finite(min, "min");
        max = finite(max, "max");
        if (max < min) {
            throw new IllegalArgumentException("stat max must be >= min: " + min + ".." + max);
        }
        // 基础值本身也受同一上下限约束，避免“注册时越界、读取时才被裁剪”的隐式状态。
        base = Math.max(min, Math.min(max, base));
    }

    /** 默认定义：基础 0，无上下限。 */
    public static StatDefinition of(StatKey key) {
        return new StatDefinition(key, 0.0, -Double.MAX_VALUE, Double.MAX_VALUE);
    }

    /** 基础值 + 上下限。 */
    public static StatDefinition of(StatKey key, double base, double min, double max) {
        return new StatDefinition(key, base, min, max);
    }

    private static double finite(double value, String field) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("stat " + field + " must be finite: " + value);
        }
        return value;
    }
}
