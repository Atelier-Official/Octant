package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.TriggerRegistry;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 触发器开关表：16 类内置 + 下游注册的自定义类型。
 *
 * <p>内置类型默认全开，配置键支持 {@code on-} 前缀别名；自定义类型注册后
 * 默认开启（没有 Bukkit 事件，只由 {@code CustomTriggerService.fire} 驱动），
 * 也可以在 {@code modules/action.yml} 的 {@code triggers.<type>} 里显式关掉。</p>
 */
public final class SimpleTriggerRegistry implements TriggerRegistry {

    private final Map<String, Boolean> enabled = new LinkedHashMap<>();
    private final Map<String, String> descriptions = new LinkedHashMap<>();

    public SimpleTriggerRegistry(Map<String, Boolean> configured) {
        for (String type : ActionTriggerTypes.BUILTIN) {
            enabled.put(type, true);
        }
        if (configured != null) {
            configured.forEach((key, value) ->
                    enabled.put(ActionTriggerTypes.canonical(key), value));
        }
    }

    @Override
    public Set<String> types() {
        return Set.copyOf(enabled.keySet());
    }

    @Override
    public boolean enabled(String type) {
        return type != null && Boolean.TRUE.equals(
                enabled.get(ActionTriggerTypes.canonical(type)));
    }

    @Override
    public boolean custom(String type) {
        return type != null && descriptions.containsKey(type.trim().toLowerCase(Locale.ROOT));
    }

    /** 登记自定义触发器；与内置或已注册类型重名、名字为空时返回 {@code false}。 */
    boolean register(String type, String description) {
        if (type == null || type.isBlank()) {
            return false;
        }
        String key = ActionTriggerTypes.canonical(type);
        if (ActionTriggerTypes.BUILTIN.contains(key) || descriptions.containsKey(key)) {
            return false;
        }
        descriptions.put(key, description == null ? "" : description);
        enabled.putIfAbsent(key, true);
        return true;
    }

    /** 移除自定义触发器；原本不存在返回 {@code false}。 */
    boolean unregister(String type) {
        if (type == null || type.isBlank()) {
            return false;
        }
        String key = ActionTriggerTypes.canonical(type);
        if (descriptions.remove(key) == null) {
            return false;
        }
        enabled.remove(key);
        return true;
    }

    String description(String type) {
        return type == null
                ? ""
                : descriptions.getOrDefault(type.trim().toLowerCase(Locale.ROOT), "");
    }

    Map<String, String> descriptions() {
        return Map.copyOf(descriptions);
    }

    /** 模块关闭时清空自定义项，避免下一轮启用读到上一轮脏数据。 */
    void clearCustom() {
        for (String key : descriptions.keySet()) {
            enabled.remove(key);
        }
        descriptions.clear();
    }
}
