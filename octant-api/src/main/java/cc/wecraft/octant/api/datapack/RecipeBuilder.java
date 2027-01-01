package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 配方强类型 Builder。
 *
 * <p>覆盖工作台有形状/无形状、熔炉/高炉/烟熏炉/营火、切石机六类；其他配方
 * （锻造模板、自定义 serializer）继续走 {@link DataPackBuilder#raw(String, String)}。
 * 字段名按 1.21+ 的 recipe JSON 输出，结果使用 {@code id} 而不是旧版 {@code item}。</p>
 */
public final class RecipeBuilder {

    private final String type;
    private String group;
    private String category;
    private Boolean showNotification;
    private List<String> pattern;
    private final Map<Character, RecipeIngredient> key = new LinkedHashMap<>();
    private final List<RecipeIngredient> ingredients = new ArrayList<>();
    private RecipeIngredient ingredient;
    private RecipeResult result;
    private Double experience;
    private Integer cookingTime;

    private RecipeBuilder(String type) {
        this.type = type;
    }

    public static RecipeBuilder shaped() {
        return new RecipeBuilder("minecraft:crafting_shaped");
    }

    public static RecipeBuilder shapeless() {
        return new RecipeBuilder("minecraft:crafting_shapeless");
    }

    public static RecipeBuilder smelting() {
        return new RecipeBuilder("minecraft:smelting");
    }

    public static RecipeBuilder blasting() {
        return new RecipeBuilder("minecraft:blasting");
    }

    public static RecipeBuilder smoking() {
        return new RecipeBuilder("minecraft:smoking");
    }

    public static RecipeBuilder campfireCooking() {
        return new RecipeBuilder("minecraft:campfire_cooking");
    }

    public static RecipeBuilder stonecutting() {
        return new RecipeBuilder("minecraft:stonecutting");
    }

    public RecipeBuilder group(String group) {
        this.group = text(group, "group");
        return this;
    }

    public RecipeBuilder category(String category) {
        this.category = text(category, "category");
        return this;
    }

    public RecipeBuilder showNotification(boolean showNotification) {
        this.showNotification = showNotification;
        return this;
    }

    /**
     * 设置有形状配方的三行 pattern；空格表示空槽位。
     */
    public RecipeBuilder pattern(String... rows) {
        Objects.requireNonNull(rows, "rows");
        if (rows.length < 1 || rows.length > 3) {
            throw new IllegalArgumentException("shaped recipe pattern must have 1..3 rows");
        }
        List<String> copy = new ArrayList<>();
        int width = -1;
        for (String row : rows) {
            String value = Objects.requireNonNullElse(row, "");
            if (value.isEmpty() || value.length() > 3) {
                throw new IllegalArgumentException("shaped recipe row must be 1..3 chars: " + row);
            }
            if (width < 0) {
                width = value.length();
            } else if (value.length() != width) {
                throw new IllegalArgumentException("shaped recipe rows must have equal width");
            }
            copy.add(value);
        }
        this.pattern = List.copyOf(copy);
        return this;
    }

    public RecipeBuilder key(char symbol, RecipeIngredient ingredient) {
        if (symbol == ' ') {
            throw new IllegalArgumentException("space cannot be used as a shaped recipe key");
        }
        if (key.containsKey(symbol)) {
            throw new IllegalArgumentException("duplicate shaped recipe key: " + symbol);
        }
        key.put(symbol, Objects.requireNonNull(ingredient, "ingredient"));
        return this;
    }

    public RecipeBuilder ingredient(RecipeIngredient ingredient) {
        this.ingredient = Objects.requireNonNull(ingredient, "ingredient");
        return this;
    }

    public RecipeBuilder ingredient(String itemId) {
        return ingredient(RecipeIngredient.item(itemId));
    }

    public RecipeBuilder ingredients(List<RecipeIngredient> ingredients) {
        Objects.requireNonNull(ingredients, "ingredients");
        this.ingredients.clear();
        for (RecipeIngredient ingredient : ingredients) {
            this.ingredients.add(Objects.requireNonNull(ingredient, "ingredient"));
        }
        return this;
    }

    public RecipeBuilder result(RecipeResult result) {
        this.result = Objects.requireNonNull(result, "result");
        return this;
    }

    public RecipeBuilder result(String itemId, int count) {
        return result(RecipeResult.of(itemId, count));
    }

    public RecipeBuilder experience(double experience) {
        if (experience < 0.0D || !Double.isFinite(experience)) {
            throw new IllegalArgumentException("recipe experience must be finite and non-negative");
        }
        this.experience = experience;
        return this;
    }

    public RecipeBuilder cookingTime(int ticks) {
        if (ticks < 1) {
            throw new IllegalArgumentException("recipe cookingTime must be positive");
        }
        this.cookingTime = ticks;
        return this;
    }

    String json() {
        Objects.requireNonNull(result, "result");
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("type", type);
        if (group != null) {
            json.put("group", group);
        }
        if (category != null) {
            json.put("category", category);
        }
        if (showNotification != null) {
            json.put("show_notification", showNotification);
        }
        if ("minecraft:crafting_shaped".equals(type)) {
            buildShaped(json);
        } else if ("minecraft:crafting_shapeless".equals(type)) {
            buildShapeless(json);
        } else if ("minecraft:stonecutting".equals(type)) {
            buildStonecutting(json);
        } else {
            buildCooking(json);
        }
        json.put("result", result.toJson());
        return DataPackJson.write(json);
    }

    private void buildShaped(Map<String, Object> json) {
        if (pattern == null || pattern.isEmpty()) {
            throw new IllegalStateException("shaped recipe requires pattern");
        }
        for (String row : pattern) {
            for (char symbol : row.toCharArray()) {
                if (symbol != ' ' && !key.containsKey(symbol)) {
                    throw new IllegalStateException("shaped recipe key is missing: " + symbol);
                }
            }
        }
        Map<String, Object> keyJson = new LinkedHashMap<>();
        key.forEach((symbol, ingredient) -> keyJson.put(String.valueOf(symbol), ingredient.toJson()));
        json.put("pattern", pattern);
        json.put("key", keyJson);
    }

    private void buildShapeless(Map<String, Object> json) {
        if (ingredients.isEmpty()) {
            throw new IllegalStateException("shapeless recipe requires ingredients");
        }
        json.put("ingredients", ingredients.stream().map(RecipeIngredient::toJson).toList());
    }

    private void buildStonecutting(Map<String, Object> json) {
        if (ingredient == null) {
            throw new IllegalStateException("stonecutting recipe requires ingredient");
        }
        json.put("ingredient", ingredient.toJson());
    }

    private void buildCooking(Map<String, Object> json) {
        if (ingredient == null) {
            throw new IllegalStateException("cooking recipe requires ingredient");
        }
        json.put("ingredient", ingredient.toJson());
        json.put("experience", experience == null ? 0.0D : experience);
        json.put("cookingtime", cookingTime == null ? 200 : cookingTime);
    }

    private static String text(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("recipe " + field + " must not be blank");
        }
        return text;
    }
}
