package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 掉落表（loot table）强类型 Builder。
 *
 * <p>覆盖插件最常写的结构：一个或多个 pool、每个 pool 的 rolls/entries/conditions/
 * functions，以及顶层 functions。复杂 predicate、自定义 number provider 仍可通过
 * {@link LootFunctionBuilder#of(String, Map)} 与 {@link LootConditionBuilder#of(String, Map)}
 * 扩展，或直接使用 raw JSON。</p>
 */
public final class LootTableBuilder {

    private String type;
    private String randomSequence;
    private final List<LootPoolBuilder> pools = new ArrayList<>();
    private final List<LootFunctionBuilder> functions = new ArrayList<>();

    private LootTableBuilder() {
    }

    public static LootTableBuilder builder() {
        return new LootTableBuilder();
    }

    /**
     * 可选 loot table 类型，例如 {@code minecraft:chest}、{@code minecraft:entity}。
     * 不设置时不写入 {@code type}。
     */
    public LootTableBuilder type(String type) {
        this.type = text(type, "type");
        return this;
    }

    /**
     * 可选随机序列名；用于同一战利品表在多处生成时保持随机序列稳定。
     */
    public LootTableBuilder randomSequence(String randomSequence) {
        this.randomSequence = text(randomSequence, "randomSequence");
        return this;
    }

    public LootTableBuilder pool(Consumer<LootPoolBuilder> builder) {
        LootPoolBuilder pool = LootPoolBuilder.builder();
        Objects.requireNonNull(builder, "builder").accept(pool);
        pools.add(pool);
        return this;
    }

    public LootTableBuilder function(LootFunctionBuilder function) {
        functions.add(Objects.requireNonNull(function, "function"));
        return this;
    }

    Map<String, Object> toJson() {
        if (pools.isEmpty()) {
            throw new IllegalStateException("loot table requires at least one pool");
        }
        Map<String, Object> json = new LinkedHashMap<>();
        if (type != null) {
            json.put("type", type);
        }
        if (randomSequence != null) {
            json.put("random_sequence", randomSequence);
        }
        json.put("pools", pools.stream().map(LootPoolBuilder::toJson).toList());
        if (!functions.isEmpty()) {
            json.put("functions", functions.stream().map(LootFunctionBuilder::toJson).toList());
        }
        return json;
    }

    private static String text(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("loot table " + field + " must not be blank");
        }
        return text;
    }
}
