package cc.wecraft.octant.api.datapack;

import java.util.Objects;

/**
 * 配方原料。支持物品 ID 与物品标签两种最常见形式。
 *
 * <p>1.21.2+ 的 recipe JSON 使用字符串形式：物品 ID 直接写
 * {@code "minecraft:apple"}，标签写 {@code "#minecraft:..."}。旧式
 * {@code {"item":"..."}} / {@code {"tag":"..."}} 会被 1.21.11 服务端拒绝。</p>
 */
public final class RecipeIngredient {

    private final String item;
    private final String tag;

    private RecipeIngredient(String item, String tag) {
        this.item = item;
        this.tag = tag;
    }

    public static RecipeIngredient item(String itemId) {
        return new RecipeIngredient(id(itemId, "ingredient"), null);
    }

    public static RecipeIngredient tag(String tagId) {
        String value = id(tagId, "tag");
        if (!value.startsWith("#")) {
            value = "#" + value;
        }
        return new RecipeIngredient(null, value);
    }

    /**
     * 1.21.2+ 的 recipe ingredient 是字符串（物品 ID 或 #标签），不是
     * {@code {"item":...}} 对象；旧式对象写法会被 1.21.11 服务端拒绝。
     */
    String toJson() {
        return item != null ? item : tag;
    }

    private static String id(String value, String field) {
        String id = Objects.requireNonNullElse(value, "").trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("recipe " + field + " must not be blank");
        }
        return id;
    }
}
