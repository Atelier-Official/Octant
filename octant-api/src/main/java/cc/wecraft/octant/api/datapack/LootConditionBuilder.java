package cc.wecraft.octant.api.datapack;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 掉落表条件（loot condition）。
 *
 * <p>覆盖随机概率、爆炸存活、玩家击杀三类最常用条件；实体/工具/附魔等复杂
 * predicate 通过 {@link #of(String, Map)} 扩展。</p>
 */
public final class LootConditionBuilder {

    private final String type;
    private final Map<String, Object> data = new LinkedHashMap<>();

    private LootConditionBuilder(String type) {
        this.type = Objects.requireNonNullElse(type, "").trim();
        if (this.type.isEmpty()) {
            throw new IllegalArgumentException("loot condition type must not be blank");
        }
    }

    public static LootConditionBuilder of(String type) {
        return new LootConditionBuilder(type);
    }

    public static LootConditionBuilder of(String type, Map<String, Object> data) {
        LootConditionBuilder condition = new LootConditionBuilder(type);
        Objects.requireNonNull(data, "data").forEach(condition::with);
        return condition;
    }

    public static LootConditionBuilder randomChance(double chance) {
        if (chance < 0.0D || chance > 1.0D || !Double.isFinite(chance)) {
            throw new IllegalArgumentException("loot random_chance must be 0..1: " + chance);
        }
        return new LootConditionBuilder("minecraft:random_chance").with("chance", chance);
    }

    public static LootConditionBuilder randomChanceWithLooting(double chance, double lootingMultiplier) {
        if (chance < 0.0D || chance > 1.0D || !Double.isFinite(chance)) {
            throw new IllegalArgumentException("loot random_chance chance must be 0..1: " + chance);
        }
        if (lootingMultiplier < 0.0D || !Double.isFinite(lootingMultiplier)) {
            throw new IllegalArgumentException("loot random_chance looting multiplier must be finite and non-negative");
        }
        return new LootConditionBuilder("minecraft:random_chance_with_looting")
                .with("chance", chance)
                .with("looting_multiplier", lootingMultiplier);
    }

    public static LootConditionBuilder survivesExplosion() {
        return new LootConditionBuilder("minecraft:survives_explosion");
    }

    public static LootConditionBuilder killedByPlayer() {
        return new LootConditionBuilder("minecraft:killed_by_player");
    }

    public LootConditionBuilder with(String key, Object value) {
        String name = Objects.requireNonNullElse(key, "").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("loot condition field name must not be blank");
        }
        data.put(name, value);
        return this;
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("condition", type);
        json.putAll(data);
        return json;
    }
}
