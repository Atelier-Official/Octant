package cc.wecraft.octant.api.datapack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 进度条件。提供最常用的触发器工厂，其余触发器通过 {@link #of(String, Map)} 扩展。
 *
 * <p>条件 JSON 仍然保留 Map 入口，是因为 1.21 的 predicate 结构很大；强类型只
 * 覆盖插件最常写的 item/entity/tick 场景，避免做出一个永远不完整的 DSL。</p>
 */
public record AdvancementCriterion(String trigger, Map<String, Object> conditions) {

    public AdvancementCriterion {
        trigger = Objects.requireNonNullElse(trigger, "").trim();
        if (trigger.isEmpty()) {
            throw new IllegalArgumentException("advancement trigger must not be blank");
        }
        conditions = conditions == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(conditions));
    }

    public static AdvancementCriterion of(String trigger, Map<String, Object> conditions) {
        return new AdvancementCriterion(trigger, conditions);
    }

    public static AdvancementCriterion impossible() {
        return new AdvancementCriterion("minecraft:impossible", Map.of());
    }

    public static AdvancementCriterion tick() {
        return new AdvancementCriterion("minecraft:tick", Map.of());
    }

    public static AdvancementCriterion inventoryChanged(String itemId) {
        return new AdvancementCriterion("minecraft:inventory_changed",
                Map.of("items", List.of(Map.of("items", item(itemId)))));
    }

    public static AdvancementCriterion usingItem(String itemId) {
        return new AdvancementCriterion("minecraft:using_item",
                Map.of("item", Map.of("items", item(itemId))));
    }

    public static AdvancementCriterion consumeItem(String itemId) {
        return new AdvancementCriterion("minecraft:consume_item",
                Map.of("item", Map.of("items", item(itemId))));
    }

    public static AdvancementCriterion playerKilledEntity(String entityId) {
        return new AdvancementCriterion("minecraft:player_killed_entity",
                Map.of("entity", Map.of("type", item(entityId))));
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("trigger", trigger);
        if (!conditions.isEmpty()) {
            json.put("conditions", conditions);
        }
        return json;
    }

    private static String item(String value) {
        String item = Objects.requireNonNullElse(value, "").trim();
        if (item.isEmpty()) {
            throw new IllegalArgumentException("advancement criterion id must not be blank");
        }
        return item;
    }
}
