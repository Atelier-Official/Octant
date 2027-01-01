package cc.wecraft.octant.api.craft;

import cc.wecraft.octant.api.item.ItemRef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 不可变炼制配方。
 *
 * <p>配方只描述材料、产物与结算参数，不包含具体工位方块、菜单或业务等级体系。
 * 品质权重按插入顺序参与掷骰；权重和不要求等于 1，结算时会自动归一化。
 * {@code qualityResults} 为可选的分品质产物表：掷出的品质有对应条目时用该条目产物，
 * 否则回落到 {@code results}，因此老配方不写该表也能照常运行。</p>
 */
public record Recipe(
        String id,
        String station,
        List<ItemRef> ingredients,
        List<ItemRef> results,
        long durationTicks,
        int requiredLevel,
        String permission,
        double fee,
        double successChance,
        Map<String, Double> qualityWeights,
        Map<String, List<ItemRef>> qualityResults,
        int experience) {

    public Recipe {
        id = requireText(id, "recipe id");
        station = requireText(station, "station");
        ingredients = List.copyOf(ingredients == null ? List.of() : ingredients);
        results = List.copyOf(results == null ? List.of() : results);
        if (durationTicks < 0) {
            throw new IllegalArgumentException("durationTicks must be >= 0");
        }
        if (requiredLevel < 0) {
            throw new IllegalArgumentException("requiredLevel must be >= 0");
        }
        permission = permission == null ? "" : permission.trim();
        if (!Double.isFinite(fee) || fee < 0) {
            throw new IllegalArgumentException("fee must be finite and >= 0");
        }
        if (!Double.isFinite(successChance) || successChance < 0 || successChance > 1) {
            throw new IllegalArgumentException("successChance must be within 0..1");
        }
        if (experience < 0) {
            throw new IllegalArgumentException("experience must be >= 0");
        }
        Map<String, Double> weights = new LinkedHashMap<>();
        if (qualityWeights != null) {
            qualityWeights.forEach((quality, weight) -> {
                if (!Double.isFinite(weight) || weight < 0) {
                    throw new IllegalArgumentException("quality weight must be finite and >= 0: " + quality);
                }
                weights.put(requireText(quality, "quality"), weight);
            });
        }
        if (weights.isEmpty()) {
            weights.put("normal", 1.0);
        }
        if (weights.values().stream().mapToDouble(Double::doubleValue).sum() <= 0) {
            throw new IllegalArgumentException("at least one quality weight must be positive");
        }
        qualityWeights = Collections.unmodifiableMap(weights);

        Map<String, List<ItemRef>> byQuality = new LinkedHashMap<>();
        if (qualityResults != null) {
            qualityResults.forEach((quality, items) -> {
                String name = requireText(quality, "quality-results quality");
                if (!weights.containsKey(name)) {
                    throw new IllegalArgumentException(
                            "quality-results refers to unknown quality: " + name);
                }
                List<ItemRef> copy = List.copyOf(items == null ? List.of() : items);
                if (copy.isEmpty()) {
                    throw new IllegalArgumentException(
                            "quality-results." + name + " must not be empty");
                }
                byQuality.put(name, copy);
            });
        }
        qualityResults = Collections.unmodifiableMap(byQuality);
    }

    /** 按掷出的品质取产物；该品质没有专属产物时回落到通用 {@link #results}。 */
    public List<ItemRef> resultsFor(String quality) {
        if (quality == null || quality.isBlank()) {
            return results;
        }
        List<ItemRef> specific = qualityResults.get(quality.trim());
        return specific == null || specific.isEmpty() ? results : specific;
    }

    /** 创建一个只含材料、产物和读条码数的简单配方。 */
    public static Recipe of(String id, String station, List<ItemRef> ingredients,
                            List<ItemRef> results, long durationTicks) {
        return builder(id, station)
                .ingredients(ingredients)
                .results(results)
                .durationTicks(durationTicks)
                .build();
    }

    public static Builder builder(String id, String station) {
        return new Builder(id, station);
    }

    /** 配方构建器，避免业务侧填写一长串位置参数。 */
    public static final class Builder {
        private final String id;
        private final String station;
        private final List<ItemRef> ingredients = new ArrayList<>();
        private final List<ItemRef> results = new ArrayList<>();
        private final Map<String, Double> qualityWeights = new LinkedHashMap<>();
        private final Map<String, List<ItemRef>> qualityResults = new LinkedHashMap<>();
        private long durationTicks;
        private int requiredLevel;
        private String permission = "";
        private double fee;
        private double successChance = 1.0;
        private int experience;

        private Builder(String id, String station) {
            this.id = id;
            this.station = station;
        }

        public Builder ingredient(ItemRef item) {
            ingredients.add(Objects.requireNonNull(item, "item"));
            return this;
        }

        public Builder ingredients(List<ItemRef> items) {
            ingredients.clear();
            ingredients.addAll(Objects.requireNonNull(items, "items"));
            return this;
        }

        public Builder result(ItemRef item) {
            results.add(Objects.requireNonNull(item, "item"));
            return this;
        }

        public Builder results(List<ItemRef> items) {
            results.clear();
            results.addAll(Objects.requireNonNull(items, "items"));
            return this;
        }

        public Builder durationTicks(long value) {
            durationTicks = value;
            return this;
        }

        public Builder requiredLevel(int value) {
            requiredLevel = value;
            return this;
        }

        public Builder permission(String value) {
            permission = value;
            return this;
        }

        public Builder fee(double value) {
            fee = value;
            return this;
        }

        public Builder successChance(double value) {
            successChance = value;
            return this;
        }

        public Builder quality(String quality, double weight) {
            qualityWeights.put(quality, weight);
            return this;
        }

        public Builder qualityWeights(Map<String, Double> values) {
            qualityWeights.clear();
            qualityWeights.putAll(Objects.requireNonNull(values, "values"));
            return this;
        }

        /** 为某个品质档位指定专属产物；品质必须已出现在 {@link #quality(String, double)} 中。 */
        public Builder qualityResult(String quality, List<ItemRef> items) {
            qualityResults.put(Objects.requireNonNull(quality, "quality"),
                    List.copyOf(Objects.requireNonNull(items, "items")));
            return this;
        }

        public Builder qualityResults(Map<String, List<ItemRef>> values) {
            qualityResults.clear();
            qualityResults.putAll(Objects.requireNonNull(values, "values"));
            return this;
        }

        public Builder experience(int value) {
            experience = value;
            return this;
        }

        public Recipe build() {
            return new Recipe(id, station, ingredients, results, durationTicks, requiredLevel,
                    permission, fee, successChance, qualityWeights, qualityResults, experience);
        }
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
