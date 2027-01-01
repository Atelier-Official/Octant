package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 掉落表池（pool）。
 *
 * <p>一个 pool 表示一次独立抽取：{@code rolls} 决定抽几次，{@code entries} 决定候选，
 * {@code conditions}/{@code functions} 分别作用于整个 pool。</p>
 */
public final class LootPoolBuilder {

    private int rolls = 1;
    private double bonusRolls;
    private final List<LootEntryBuilder> entries = new ArrayList<>();
    private final List<LootConditionBuilder> conditions = new ArrayList<>();
    private final List<LootFunctionBuilder> functions = new ArrayList<>();

    private LootPoolBuilder() {
    }

    static LootPoolBuilder builder() {
        return new LootPoolBuilder();
    }

    public LootPoolBuilder rolls(int rolls) {
        if (rolls < 0) {
            throw new IllegalArgumentException("loot pool rolls must be non-negative: " + rolls);
        }
        this.rolls = rolls;
        return this;
    }

    public LootPoolBuilder bonusRolls(double bonusRolls) {
        if (bonusRolls < 0.0D || !Double.isFinite(bonusRolls)) {
            throw new IllegalArgumentException("loot pool bonusRolls must be finite and non-negative");
        }
        this.bonusRolls = bonusRolls;
        return this;
    }

    public LootPoolBuilder entry(LootEntryBuilder entry) {
        entries.add(Objects.requireNonNull(entry, "entry"));
        return this;
    }

    public LootPoolBuilder condition(LootConditionBuilder condition) {
        conditions.add(Objects.requireNonNull(condition, "condition"));
        return this;
    }

    public LootPoolBuilder function(LootFunctionBuilder function) {
        functions.add(Objects.requireNonNull(function, "function"));
        return this;
    }

    Map<String, Object> toJson() {
        if (entries.isEmpty()) {
            throw new IllegalStateException("loot pool requires at least one entry");
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("rolls", rolls);
        if (bonusRolls > 0.0D) {
            json.put("bonus_rolls", bonusRolls);
        }
        json.put("entries", entries.stream().map(LootEntryBuilder::toJson).toList());
        if (!conditions.isEmpty()) {
            json.put("conditions", conditions.stream().map(LootConditionBuilder::toJson).toList());
        }
        if (!functions.isEmpty()) {
            json.put("functions", functions.stream().map(LootFunctionBuilder::toJson).toList());
        }
        return json;
    }
}
