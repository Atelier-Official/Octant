package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 进度（advancement）强类型 Builder。
 *
 * <p>用于最常见的“父进度 + 显示信息 + 一个/多个 criterion + requirements”结构；
 * 复杂 predicate、custom trigger 仍可走 {@link AdvancementCriterion#of(String, Map)}
 * 或 raw JSON。Builder 只负责生成 JSON，不把 Minecraft 的全部 schema 硬编码成 Java
 * 类型，避免版本升级时 API 被冻结。</p>
 */
public final class AdvancementBuilder {

    private static final Pattern CRITERION_NAME = Pattern.compile("[a-z0-9_.-]{1,64}");

    private String parent;
    private AdvancementDisplay display;
    private final Map<String, AdvancementCriterion> criteria = new LinkedHashMap<>();
    private List<List<String>> requirements;
    private AdvancementRewards rewards;

    private AdvancementBuilder() {
    }

    public static AdvancementBuilder builder() {
        return new AdvancementBuilder();
    }

    public AdvancementBuilder parent(String parent) {
        this.parent = id(parent, "parent");
        return this;
    }

    public AdvancementBuilder display(AdvancementDisplay display) {
        this.display = Objects.requireNonNull(display, "display");
        return this;
    }

    public AdvancementBuilder criterion(String name, AdvancementCriterion criterion) {
        String key = Objects.requireNonNullElse(name, "").trim();
        if (!CRITERION_NAME.matcher(key).matches()) {
            throw new IllegalArgumentException("invalid advancement criterion name: " + name);
        }
        if (criteria.containsKey(key)) {
            throw new IllegalArgumentException("duplicate advancement criterion: " + key);
        }
        criteria.put(key, Objects.requireNonNull(criterion, "criterion"));
        return this;
    }

    public AdvancementBuilder requirements(List<List<String>> requirements) {
        Objects.requireNonNull(requirements, "requirements");
        List<List<String>> copy = new ArrayList<>();
        for (List<String> group : requirements) {
            Objects.requireNonNull(group, "requirements group");
            List<String> names = new ArrayList<>();
            for (String name : group) {
                String key = Objects.requireNonNullElse(name, "").trim();
                if (!CRITERION_NAME.matcher(key).matches()) {
                    throw new IllegalArgumentException("invalid advancement criterion name: " + name);
                }
                names.add(key);
            }
            copy.add(List.copyOf(names));
        }
        this.requirements = List.copyOf(copy);
        return this;
    }

    public AdvancementBuilder rewards(AdvancementRewards rewards) {
        this.rewards = Objects.requireNonNull(rewards, "rewards");
        return this;
    }

    String json() {
        if (criteria.isEmpty()) {
            throw new IllegalStateException("advancement requires at least one criterion");
        }
        if (requirements != null) {
            for (List<String> group : requirements) {
                for (String name : group) {
                    if (!criteria.containsKey(name)) {
                        throw new IllegalStateException("advancement requirement references unknown criterion: " + name);
                    }
                }
            }
        }
        Map<String, Object> json = new LinkedHashMap<>();
        if (parent != null) {
            json.put("parent", parent);
        }
        if (display != null) {
            json.put("display", display.toJson());
        }
        Map<String, Object> criterionJson = new LinkedHashMap<>();
        criteria.forEach((name, criterion) -> criterionJson.put(name, criterion.toJson()));
        json.put("criteria", criterionJson);
        if (requirements != null) {
            json.put("requirements", requirements);
        }
        if (rewards != null) {
            json.put("rewards", rewards.toJson());
        }
        return DataPackJson.write(json);
    }

    private static String id(String value, String field) {
        String id = Objects.requireNonNullElse(value, "").trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("advancement " + field + " must not be blank");
        }
        return id;
    }
}
