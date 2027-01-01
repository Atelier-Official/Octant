package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.CustomTriggerService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 自定义触发器实现：注册表 + 运行期派发。
 *
 * <p>注册只登记“名字与说明 + 默认开启”，不做任何监听器装配；真正的时机由
 * 下游在自己的事件回调里调用 {@link #fire}。注销时先确认没有已加载技能引用，
 * 再移除，避免出现“技能还在、触发入口没了”的半套状态。</p>
 */
public final class SimpleCustomTriggerService implements CustomTriggerService {

    private final SimpleTriggerRegistry registry;
    private final SimpleActionService service;
    private final ActionTriggerRuntime runtime;

    public SimpleCustomTriggerService(
            SimpleTriggerRegistry registry,
            SimpleActionService service,
            ActionTriggerRuntime runtime) {
        this.registry = registry;
        this.service = service;
        this.runtime = runtime;
    }

    @Override
    public boolean register(String type, String description) {
        return registry.register(type, description);
    }

    @Override
    public boolean unregister(String type) {
        if (type == null || type.isBlank()) {
            return false;
        }
        String key = ActionTriggerTypes.canonical(type);
        if (!registry.custom(key) || inUse(key)) {
            return false;
        }
        return registry.unregister(key);
    }

    @Override
    public List<String> customTypes() {
        List<String> types = new ArrayList<>(registry.descriptions().keySet());
        types.sort(String::compareTo);
        return List.copyOf(types);
    }

    @Override
    public String description(String type) {
        return registry.description(type);
    }

    @Override
    public int fire(UUID casterId, String trigger) {
        return fire(casterId, trigger, Map.of());
    }

    @Override
    public int fire(UUID casterId, String trigger, Map<String, String> placeholders) {
        String key = trigger == null ? "" : ActionTriggerTypes.canonical(trigger);
        if (!registry.custom(key)) {
            return 0;
        }
        return runtime.fire(casterId, key, placeholders == null ? Map.of() : placeholders);
    }

    private boolean inUse(String type) {
        for (ActionLine line : service.all()) {
            if (type.equals(line.triggerType())) {
                return true;
            }
        }
        return false;
    }

    /** 只读说明表，供诊断与文档展示。 */
    public Map<String, String> descriptions() {
        return Collections.unmodifiableMap(registry.descriptions());
    }

    /** 模块关闭时清理，与注册表保持同步。 */
    public void clear() {
        registry.clearCustom();
    }
}
