package cc.wecraft.octant.api.util;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 概率与权重抽取。
 *
 * <p>用于技能触发率、品质权重、材料掉落等场景。随机源固定为
 * {@link ThreadLocalRandom}，不持有全局状态；调用方仍应在主线程使用，
 * 避免把业务随机与异步线程混在一起。</p>
 *
 * <p>概率参数是 {@code 0..1} 的比例：{@code 0} 恒不通过，{@code 1} 恒通过，
 * 超出范围会按边界裁剪而不是抛异常，方便配置热改。</p>
 */
public final class Rolls {

    private Rolls() {
    }

    /**
     * 按比例判定是否命中；{@code <=0} 返回 false，{@code >=1} 返回 true。
     *
     * <p>NaN 或无穷大属于配置错误，抛 {@link IllegalArgumentException}。</p>
     */
    public static boolean chance(double probability) {
        if (!Double.isFinite(probability)) {
            throw new IllegalArgumentException("probability must be finite");
        }
        if (probability <= 0.0D) {
            return false;
        }
        if (probability >= 1.0D) {
            return true;
        }
        return ThreadLocalRandom.current().nextDouble() < probability;
    }

    /**
     * 在闭区间 {@code [minInclusive, maxInclusive]} 内取整数。
     */
    public static int range(int minInclusive, int maxInclusive) {
        if (minInclusive > maxInclusive) {
            throw new IllegalArgumentException("minInclusive must be <= maxInclusive");
        }
        if (minInclusive == maxInclusive) {
            return minInclusive;
        }
        return (int) ThreadLocalRandom.current()
                .nextLong(minInclusive, (long) maxInclusive + 1L);
    }

    /**
     * 按权重取一个键；权重为 0 的键不参与，全部为 0 时返回空。
     *
     * <p>权重按 Map 的迭代顺序累加，权重必须是非负有限数；负数、NaN、无穷大
     * 或 null 键都属于配置错误，直接抛 {@link IllegalArgumentException}，
     * 避免把坏配置静默当成“抽不中”。</p>
     */
    public static <T> Optional<T> pick(Map<T, Double> weights) {
        Objects.requireNonNull(weights, "weights");

        double total = 0.0D;
        for (Map.Entry<T, Double> entry : weights.entrySet()) {
            if (entry.getKey() == null) {
                throw new IllegalArgumentException("weight key must not be null");
            }
            double weight = requireWeight(entry.getValue());
            total += weight;
            if (!Double.isFinite(total)) {
                throw new IllegalArgumentException("total weight must be finite");
            }
        }
        if (total <= 0.0D) {
            return Optional.empty();
        }

        double roll = ThreadLocalRandom.current().nextDouble(total);
        T last = null;
        for (Map.Entry<T, Double> entry : weights.entrySet()) {
            double weight = entry.getValue();
            if (weight <= 0.0D) {
                continue;
            }
            last = entry.getKey();
            roll -= weight;
            if (roll < 0.0D) {
                return Optional.of(last);
            }
        }
        return Optional.ofNullable(last);
    }

    private static double requireWeight(Double weight) {
        if (weight == null || !Double.isFinite(weight) || weight < 0.0D) {
            throw new IllegalArgumentException("weight must be a non-negative finite number");
        }
        return weight;
    }
}
