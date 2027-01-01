package cc.wecraft.octant.api.stat;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一条运行时属性修饰符。
 *
 * <p>{@code source} 是幂等键的一部分：同一个来源、同一个属性、同一种计算方式
 * 与同一优先级重复注册时，容器会用新值替换旧值，而不是叠加。这样装备刷新、
 * 配置文件热重载或事件重复触发不会把加成算两遍。</p>
 *
 * <p>{@code priority} 只影响同一种计算方式内部的求和顺序；由于固定值与百分比
 * 各自加算，优先级不会改变最终总值，只用于诊断和未来需要排序的扩展。</p>
 */
public record StatModifier(StatKey key, StatOperation operation, double value,
                           String source, int priority) {

    private static final Pattern SOURCE_PATTERN = Pattern.compile("[a-z0-9_.:-]{1,96}");

    public StatModifier {
        key = Objects.requireNonNull(key, "key");
        operation = Objects.requireNonNull(operation, "operation");
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("stat modifier value must be finite: " + value);
        }
        String normalizedSource = Objects.requireNonNullElse(source, "")
                .trim()
                .toLowerCase(Locale.ROOT);
        if (!SOURCE_PATTERN.matcher(normalizedSource).matches()) {
            throw new IllegalArgumentException("invalid stat modifier source: " + source);
        }
        source = normalizedSource;
    }

    /** 固定值修饰符，默认优先级 0。 */
    public static StatModifier flat(StatKey key, double value, String source) {
        return new StatModifier(key, StatOperation.ADD, value, source, 0);
    }

    /** 百分比修饰符，默认优先级 0；{@code 0.1} 表示 +10%。 */
    public static StatModifier percent(StatKey key, double value, String source) {
        return new StatModifier(key, StatOperation.PERCENT, value, source, 0);
    }

    /**
     * 幂等身份：同一属性、来源、计算方式与优先级只保留一条。
     */
    public String identity() {
        return key.key() + "|" + source + "|" + operation.name() + "|" + priority;
    }

    /** 忽略数值，只比较属性、来源、计算方式与优先级。 */
    public boolean sameSlot(StatModifier other) {
        return other != null
                && key.equals(other.key)
                && source.equals(other.source)
                && operation == other.operation
                && priority == other.priority;
    }
}
