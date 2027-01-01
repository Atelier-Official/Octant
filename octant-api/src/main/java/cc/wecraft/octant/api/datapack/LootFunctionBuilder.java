package cc.wecraft.octant.api.datapack;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 掉落表函数（loot function）。
 *
 * <p>提供零参数的常用函数（熔炼、爆炸衰减、随机附魔）和固定数量的
 * {@code set_count}；复杂 number provider、附魔等级、自定义组件通过
 * {@link #of(String, Map)} 或 {@link #with(String, Object)} 扩展。</p>
 */
public final class LootFunctionBuilder {

    private final String type;
    private final Map<String, Object> data = new LinkedHashMap<>();

    private LootFunctionBuilder(String type) {
        this.type = Objects.requireNonNullElse(type, "").trim();
        if (this.type.isEmpty()) {
            throw new IllegalArgumentException("loot function type must not be blank");
        }
    }

    public static LootFunctionBuilder of(String type) {
        return new LootFunctionBuilder(type);
    }

    public static LootFunctionBuilder of(String type, Map<String, Object> data) {
        LootFunctionBuilder function = new LootFunctionBuilder(type);
        Objects.requireNonNull(data, "data").forEach(function::with);
        return function;
    }

    public static LootFunctionBuilder setCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("loot set_count must be non-negative: " + count);
        }
        return new LootFunctionBuilder("minecraft:set_count").with("count", count);
    }

    /**
     * 固定范围数量，输出 {@code {"min":...,"max":...}}；1.21 服务端接受该简写。
     * 需要 uniform/constant 等显式 number provider 时使用 {@link #with(String, Object)}。
     */
    public static LootFunctionBuilder setCount(int min, int max) {
        if (min < 0 || max < min) {
            throw new IllegalArgumentException("invalid loot set_count range: " + min + ".." + max);
        }
        return new LootFunctionBuilder("minecraft:set_count")
                .with("count", Map.of("min", min, "max", max));
    }

    public static LootFunctionBuilder setComponents(Map<String, Object> components) {
        Objects.requireNonNull(components, "components");
        return new LootFunctionBuilder("minecraft:set_components")
                .with("components", new LinkedHashMap<>(components));
    }

    public static LootFunctionBuilder enchantRandomly() {
        return new LootFunctionBuilder("minecraft:enchant_randomly");
    }

    public static LootFunctionBuilder furnaceSmelt() {
        return new LootFunctionBuilder("minecraft:furnace_smelt");
    }

    public static LootFunctionBuilder explosionDecay() {
        return new LootFunctionBuilder("minecraft:explosion_decay");
    }

    public LootFunctionBuilder with(String key, Object value) {
        String name = Objects.requireNonNullElse(key, "").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("loot function field name must not be blank");
        }
        data.put(name, value);
        return this;
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("function", type);
        json.putAll(data);
        return json;
    }
}
