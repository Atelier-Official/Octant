package cc.wecraft.octant.api.craft;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** 成功率与品质权重掷骰。 */
public interface QualityRoll {

    /**
     * 按插入顺序做一次权重选择；{@code randomValue} 必须在 0（含）到 1（不含）之间。
     * 显式随机值用于可复现测试和持久化回放。
     */
    String roll(Map<String, Double> weights, double randomValue);

    default String roll(Map<String, Double> weights) {
        return roll(weights, ThreadLocalRandom.current().nextDouble());
    }

    /** 成功率判定；0 永远失败，1 永远成功。 */
    default boolean success(double chance) {
        if (!Double.isFinite(chance) || chance < 0 || chance > 1) {
            throw new IllegalArgumentException("chance must be within 0..1");
        }
        return chance >= 1 || chance > 0 && ThreadLocalRandom.current().nextDouble() < chance;
    }
}
