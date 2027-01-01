package cc.wecraft.octant.api.datapack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 配方结果：物品 ID + 数量 + 可选 data components。
 *
 * <p>{@code components} 用于 1.21+ 的物品组件写法，例如家具物品的
 * {@code minecraft:custom_model_data}、{@code minecraft:custom_data}；不设置时
 * 输出最小结果对象。</p>
 */
public record RecipeResult(String item, int count, Map<String, Object> components) {

    public RecipeResult {
        item = Objects.requireNonNullElse(item, "").trim();
        if (item.isEmpty()) {
            throw new IllegalArgumentException("recipe result item must not be blank");
        }
        if (count < 1 || count > 99) {
            throw new IllegalArgumentException("recipe result count must be 1..99: " + count);
        }
        components = components == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(components));
    }

    public static RecipeResult of(String item) {
        return new RecipeResult(item, 1, Map.of());
    }

    public static RecipeResult of(String item, int count) {
        return new RecipeResult(item, count, Map.of());
    }

    public static RecipeResult of(String item, int count, Map<String, Object> components) {
        return new RecipeResult(item, count, components);
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        if (!components.isEmpty()) {
            json.put("components", components);
        }
        json.put("count", count);
        json.put("id", item);
        return json;
    }
}
