package cc.wecraft.octant.api.craft;

import cc.wecraft.octant.api.item.ItemRef;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 一次性炼制报价。
 *
 * <p>报价只冻结配方快照，不检查或修改库存。{@link CraftService#start(CraftQuote)}
 * 成功占用报价后，同一报价不能再次启动，避免重复扣料或重放结算。</p>
 */
public record CraftQuote(UUID id, UUID playerId, Recipe recipe) {

    public CraftQuote {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(recipe, "recipe");
    }

    public List<ItemRef> ingredients() {
        return recipe.ingredients();
    }

    public List<ItemRef> results() {
        return recipe.results();
    }

    /** 按掷出的品质取产物；自定义 journal 应优先用它而不是固定的 {@link #results()}。 */
    public List<ItemRef> resultsFor(String quality) {
        return recipe.resultsFor(quality);
    }

    public long durationTicks() {
        return recipe.durationTicks();
    }

    public double fee() {
        return recipe.fee();
    }

    public double successChance() {
        return recipe.successChance();
    }

    public Map<String, Double> qualityWeights() {
        return recipe.qualityWeights();
    }

    public int experience() {
        return recipe.experience();
    }
}
