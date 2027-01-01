package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.StageDescriptor;
import cc.wecraft.octant.api.action.StageHandler;
import cc.wecraft.octant.api.action.StageRegistrationService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 自定义阶段注册实现。
 *
 * <p>注册同时写两处：{@link StageCatalog}（供编译器与诊断）与处理器表
 * （供执行器派发）。两处必须一致，所以注销时先确认没有已加载技能引用，
 * 再同时移除，避免出现“能编译但跑不动”的状态。</p>
 */
public final class SimpleStageRegistrationService implements StageRegistrationService {

    private final StageCatalog catalog;
    private final Map<String, StageHandler> handlers;
    private final SimpleActionService service;

    public SimpleStageRegistrationService(
            StageCatalog catalog,
            Map<String, StageHandler> handlers,
            SimpleActionService service) {
        this.catalog = catalog;
        this.handlers = handlers;
        this.service = service;
    }

    @Override
    public boolean register(StageDescriptor descriptor, StageHandler handler) {
        if (descriptor == null || handler == null) {
            return false;
        }
        String type = descriptor.type();
        if (!catalog.addCustom(descriptor)) {
            return false;
        }
        handlers.put(type, handler);
        return true;
    }

    @Override
    public boolean unregister(String type) {
        if (type == null || type.isBlank()) {
            return false;
        }
        String key = type.trim().toLowerCase(Locale.ROOT);
        if (!catalog.custom(key)) {
            return false;
        }
        if (inUse(key)) {
            return false;
        }
        handlers.remove(key);
        return catalog.removeCustom(key);
    }

    @Override
    public List<String> customTypes() {
        List<String> types = new ArrayList<>(handlers.keySet());
        types.sort(String::compareTo);
        return List.copyOf(types);
    }

    /** 是否有已加载技能（含嵌套阶段）引用该类型。 */
    private boolean inUse(String type) {
        for (ActionLine line : service.all()) {
            if (uses(line.stages(), type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean uses(List<ActionStage> stages, String type) {
        for (ActionStage stage : stages) {
            if (type.equals(stage.type()) || uses(stage.children(), type)) {
                return true;
            }
        }
        return false;
    }

    /** 供模块关闭时清理，避免下一轮启用读到上一轮的处理器。 */
    public void clear() {
        for (String type : customTypes()) {
            catalog.removeCustom(type);
        }
        handlers.clear();
    }

    /** 只读处理器视图，执行器在构造时拿走同一份引用。 */
    public Map<String, StageHandler> handlers() {
        return Collections.unmodifiableMap(handlers);
    }
}
