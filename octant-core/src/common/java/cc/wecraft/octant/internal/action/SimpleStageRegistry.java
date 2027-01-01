package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.StageDescriptor;
import cc.wecraft.octant.api.action.StageRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 阶段注册表的服务视图。
 *
 * <p>不缓存快照：每次都从 {@link StageCatalog} 现算，这样下游注册或注销后
 * 诊断命令与编辑器立刻看到最新表，不会出现“服务里还是旧 20 条”。</p>
 */
public final class SimpleStageRegistry implements StageRegistry {

    private final StageCatalog catalog;

    public SimpleStageRegistry(StageCatalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public List<StageDescriptor> descriptors() {
        List<StageDescriptor> result = new ArrayList<>(catalog.descriptors());
        result.sort(Comparator.comparing(StageDescriptor::type));
        return List.copyOf(result);
    }

    @Override
    public boolean supports(String type) {
        return catalog.supports(type);
    }

    @Override
    public StageDescriptor find(String type) {
        return catalog.find(type);
    }

    @Override
    public boolean custom(String type) {
        return catalog.custom(type);
    }

    @Override
    public List<StageDescriptor> customDescriptors() {
        List<StageDescriptor> result = new ArrayList<>(catalog.customDescriptors());
        result.sort(Comparator.comparing(StageDescriptor::type));
        return List.copyOf(result);
    }
}
