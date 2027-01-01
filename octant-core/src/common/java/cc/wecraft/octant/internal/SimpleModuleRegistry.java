package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.ModuleRegistry;
import cc.wecraft.octant.api.ModuleState;
import cc.wecraft.octant.api.OctantModule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模块注册表默认实现。
 *
 * <p>两个关键约束：</p>
 * <ol>
 *   <li><b>去重</b>：同一个 ModuleId 只允许注册一次，防止配置里两个实现互相覆盖；</li>
 *   <li><b>拓扑排序</b>：依赖必须先于被依赖模块启用，关闭时反向执行。</li>
 * </ol>
 *
 * <p>状态机是同步的：启动、reload、关闭都在服务器主线程串行发生，用
 * synchronized 足够，也避免引入额外的并发复杂度。</p>
 */
public final class SimpleModuleRegistry implements ModuleRegistry {

    /** 注册顺序保留，便于日志按声明顺序展示。 */
    private final Map<ModuleId, OctantModule> modules = new LinkedHashMap<>();

    /** 当前状态；未注册的 ID 在查询时按 DISABLED 处理。 */
    private final Map<ModuleId, ModuleState> states = new HashMap<>();

    /**
     * 注册模块；重复 ID 直接失败，不静默覆盖。
     */
    @Override
    public synchronized void register(OctantModule module) {
        ModuleId id = module.id();
        if (modules.containsKey(id)) {
            throw new IllegalStateException("module already registered: " + id);
        }
        modules.put(id, module);
        states.put(id, ModuleState.REGISTERED);
    }

    @Override
    public synchronized ModuleState state(ModuleId id) {
        return states.getOrDefault(id, ModuleState.DISABLED);
    }

    @Override
    public synchronized boolean isReady(ModuleId id) {
        return state(id) == ModuleState.ENABLED;
    }

    /**
     * 返回拓扑序；每次调用都重新计算，保证注册变化后顺序仍然正确。
     */
    @Override
    public synchronized List<ModuleId> order() {
        List<ModuleId> result = new ArrayList<>();
        Set<ModuleId> visited = new LinkedHashSet<>();
        Set<ModuleId> visiting = new LinkedHashSet<>();
        for (ModuleId id : modules.keySet()) {
            visit(id, visited, visiting, result);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 深度优先遍历依赖。
     *
     * <p>{@code visiting} 用于检测环；{@code visited} 用于避免重复加入结果。
     * 依赖缺失时直接抛异常，避免模块在半初始化状态下启动。</p>
     */
    private void visit(ModuleId id, Set<ModuleId> visited, Set<ModuleId> visiting,
                       List<ModuleId> result) {
        if (visited.contains(id)) {
            return;
        }
        if (!visiting.add(id)) {
            throw new IllegalStateException("module dependency cycle at " + id);
        }
        OctantModule module = modules.get(id);
        if (module == null) {
            throw new IllegalStateException("missing dependency module: " + id);
        }
        for (ModuleId dependency : module.dependencies()) {
            visit(dependency, visited, visiting, result);
        }
        visiting.remove(id);
        visited.add(id);
        result.add(id);
    }

    /**
     * 按拓扑序启用全部模块。
     *
     * <p>单个模块抛异常时只标记自身 FAILED，继续启用后续模块；这样某个
     * 可选能力坏掉不会把整个服务器拖死。异常直接打到 stderr，是因为内核
     * 在 P0 阶段还没有接入 Paper 日志组件。</p>
     */
    @Override
    public synchronized void enableAll() {
        for (ModuleId id : order()) {
            if (state(id) == ModuleState.ENABLED) {
                continue;
            }
            OctantModule module = modules.get(id);

            // 依赖没有成功启用时，不启动当前模块，避免半初始化后继续调用缺失服务。
            boolean dependencyReady = true;
            for (ModuleId dependency : module.dependencies()) {
                if (state(dependency) != ModuleState.ENABLED) {
                    dependencyReady = false;
                    states.put(id, ModuleState.FAILED);
                    System.err.println("[Octant] module skipped, dependency not ready: "
                            + id + " <- " + dependency);
                    break;
                }
            }
            if (!dependencyReady) {
                continue;
            }

            states.put(id, ModuleState.LOADING);
            try {
                module.onLoad();
                module.onEnable();
                states.put(id, ModuleState.ENABLED);
            } catch (Throwable error) {
                states.put(id, ModuleState.FAILED);
                System.err.println("[Octant] module failed: " + id + " -> " + error);
                error.printStackTrace(System.err);
            }
        }
    }

    /**
     * 按拓扑逆序关闭已启用模块，保证依赖方先释放。
     *
     * <p>FAILED 模块也要调用 onDisable：模块可能在 onEnable 中途失败并已拿到
     * 部分资源，必须给它清理机会。关闭异常只记录、不抛出；否则一个模块的
     * 清理失败会阻断其余模块。</p>
     */
    @Override
    public synchronized void disableAll() {
        List<ModuleId> reverse = new ArrayList<>(order());
        Collections.reverse(reverse);
        for (ModuleId id : reverse) {
            ModuleState state = state(id);
            if (state != ModuleState.ENABLED && state != ModuleState.FAILED) {
                continue;
            }
            OctantModule module = modules.get(id);
            try {
                module.onDisable();
            } catch (Throwable error) {
                System.err.println("[Octant] module disable failed: " + id + " -> " + error);
            } finally {
                states.put(id, ModuleState.DISABLED);
            }
        }
    }
}
