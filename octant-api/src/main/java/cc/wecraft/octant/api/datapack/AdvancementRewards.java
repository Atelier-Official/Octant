package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 进度奖励。只覆盖经验、配方、战利品表和函数四类常用奖励。
 */
public final class AdvancementRewards {

    private final Integer experience;
    private final List<String> recipes;
    private final List<String> loot;
    private final String function;

    private AdvancementRewards(Builder builder) {
        this.experience = builder.experience;
        this.recipes = List.copyOf(builder.recipes);
        this.loot = List.copyOf(builder.loot);
        this.function = builder.function;
    }

    public static Builder builder() {
        return new Builder();
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        if (experience != null) {
            json.put("experience", experience);
        }
        if (!recipes.isEmpty()) {
            json.put("recipes", recipes);
        }
        if (!loot.isEmpty()) {
            json.put("loot", loot);
        }
        if (function != null) {
            json.put("function", function);
        }
        return json;
    }

    public static final class Builder {

        private Integer experience;
        private final List<String> recipes = new ArrayList<>();
        private final List<String> loot = new ArrayList<>();
        private String function;

        private Builder() {
        }

        public Builder experience(int experience) {
            if (experience < 0) {
                throw new IllegalArgumentException("advancement experience must not be negative");
            }
            this.experience = experience;
            return this;
        }

        public Builder recipe(String recipeId) {
            this.recipes.add(id(recipeId, "recipe"));
            return this;
        }

        public Builder loot(String lootTableId) {
            this.loot.add(id(lootTableId, "loot table"));
            return this;
        }

        public Builder function(String functionId) {
            this.function = id(functionId, "function");
            return this;
        }

        public AdvancementRewards build() {
            return new AdvancementRewards(this);
        }

        private static String id(String value, String field) {
            String id = Objects.requireNonNullElse(value, "").trim();
            if (id.isEmpty()) {
                throw new IllegalArgumentException("advancement " + field + " must not be blank");
            }
            return id;
        }
    }
}
