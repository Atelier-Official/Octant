package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 掉落表条目（entry）。
 *
 * <p>支持最常见的 item/tag/empty/loot_table/dynamic，以及 alternatives/sequence/group
 * 三种组合条目。组合条目通过 {@link #child(LootEntryBuilder)} 添加子条目。</p>
 */
public final class LootEntryBuilder {

    private final String type;
    private String name;
    private int weight = 1;
    private int quality;
    private final List<LootConditionBuilder> conditions = new ArrayList<>();
    private final List<LootFunctionBuilder> functions = new ArrayList<>();
    private final List<LootEntryBuilder> children = new ArrayList<>();

    private LootEntryBuilder(String type) {
        this.type = type;
    }

    public static LootEntryBuilder item(String itemId) {
        return named("minecraft:item", itemId);
    }

    public static LootEntryBuilder tag(String tagId) {
        String value = text(tagId, "tag");
        if (!value.startsWith("#")) {
            value = "#" + value;
        }
        return new LootEntryBuilder("minecraft:tag").name(value);
    }

    public static LootEntryBuilder empty() {
        return new LootEntryBuilder("minecraft:empty");
    }

    public static LootEntryBuilder lootTable(String lootTableId) {
        return named("minecraft:loot_table", lootTableId);
    }

    public static LootEntryBuilder dynamic(String name) {
        return named("minecraft:dynamic", name);
    }

    public static LootEntryBuilder alternatives() {
        return new LootEntryBuilder("minecraft:alternatives");
    }

    public static LootEntryBuilder sequence() {
        return new LootEntryBuilder("minecraft:sequence");
    }

    public static LootEntryBuilder group() {
        return new LootEntryBuilder("minecraft:group");
    }

    private static LootEntryBuilder named(String type, String name) {
        return new LootEntryBuilder(type).name(text(name, "name"));
    }

    private LootEntryBuilder name(String name) {
        this.name = name;
        return this;
    }

    public LootEntryBuilder weight(int weight) {
        if (weight < 1) {
            throw new IllegalArgumentException("loot entry weight must be positive: " + weight);
        }
        this.weight = weight;
        return this;
    }

    public LootEntryBuilder quality(int quality) {
        if (quality < 0) {
            throw new IllegalArgumentException("loot entry quality must be non-negative: " + quality);
        }
        this.quality = quality;
        return this;
    }

    public LootEntryBuilder condition(LootConditionBuilder condition) {
        conditions.add(Objects.requireNonNull(condition, "condition"));
        return this;
    }

    public LootEntryBuilder function(LootFunctionBuilder function) {
        functions.add(Objects.requireNonNull(function, "function"));
        return this;
    }

    public LootEntryBuilder child(LootEntryBuilder child) {
        children.add(Objects.requireNonNull(child, "child"));
        return this;
    }

    Map<String, Object> toJson() {
        if (requiresName() && name == null) {
            throw new IllegalStateException("loot entry " + type + " requires a name");
        }
        if (isComposite() && children.isEmpty()) {
            throw new IllegalStateException("loot entry " + type + " requires at least one child");
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("type", type);
        if (name != null) {
            json.put("name", name);
        }
        if (weight != 1) {
            json.put("weight", weight);
        }
        if (quality != 0) {
            json.put("quality", quality);
        }
        if (!conditions.isEmpty()) {
            json.put("conditions", conditions.stream().map(LootConditionBuilder::toJson).toList());
        }
        if (!functions.isEmpty()) {
            json.put("functions", functions.stream().map(LootFunctionBuilder::toJson).toList());
        }
        if (!children.isEmpty()) {
            json.put("children", children.stream().map(LootEntryBuilder::toJson).toList());
        }
        return json;
    }

    private boolean requiresName() {
        return switch (type) {
            case "minecraft:item", "minecraft:tag", "minecraft:loot_table", "minecraft:dynamic" -> true;
            default -> false;
        };
    }

    private boolean isComposite() {
        return switch (type) {
            case "minecraft:alternatives", "minecraft:sequence", "minecraft:group" -> true;
            default -> false;
        };
    }

    private static String text(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("loot entry " + field + " must not be blank");
        }
        return text;
    }
}
