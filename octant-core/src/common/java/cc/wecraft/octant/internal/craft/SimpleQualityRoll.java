package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.craft.QualityRoll;

import java.util.Map;

/** 按插入顺序执行的确定性权重选择器。 */
public final class SimpleQualityRoll implements QualityRoll {

    @Override
    public String roll(Map<String, Double> weights, double randomValue) {
        if (weights == null || weights.isEmpty()) {
            throw new IllegalArgumentException("quality weights must not be empty");
        }
        if (!Double.isFinite(randomValue) || randomValue < 0 || randomValue >= 1) {
            throw new IllegalArgumentException("randomValue must be within [0, 1)");
        }
        double total = 0;
        for (Map.Entry<String, Double> entry : weights.entrySet()) {
            double weight = validWeight(entry);
            total += weight;
        }
        if (!Double.isFinite(total) || total <= 0) {
            throw new IllegalArgumentException("quality weight sum must be finite and positive");
        }
        double cursor = randomValue * total;
        double accumulated = 0;
        String lastPositive = null;
        for (Map.Entry<String, Double> entry : weights.entrySet()) {
            double weight = validWeight(entry);
            if (weight <= 0) {
                continue;
            }
            lastPositive = entry.getKey();
            accumulated += weight;
            if (cursor < accumulated) {
                return entry.getKey();
            }
        }
        // 浮点累计误差只可能落在最后一个正权重档，不能返回 null。
        return lastPositive;
    }

    private double validWeight(Map.Entry<String, Double> entry) {
        if (entry.getKey() == null || entry.getKey().isBlank()) {
            throw new IllegalArgumentException("quality must not be blank");
        }
        Double weight = entry.getValue();
        if (weight == null || !Double.isFinite(weight) || weight < 0) {
            throw new IllegalArgumentException("invalid quality weight: " + entry.getKey());
        }
        return weight;
    }
}
