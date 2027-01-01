package cc.wecraft.octant.api;

import java.util.List;

/**
 * 模块注册与生命周期调度接口。
 *
 * <p>内核实现负责三件事：去重、依赖拓扑排序、逐个启停。下游通常只读，
 * 不应直接调用 {@link #enableAll()} / {@link #disableAll()}；这两个方法
 * 暴露在 API 上是为了让测试与诊断工具能驱动同一套状态机。</p>
 */
public interface ModuleRegistry {

    /**
     * 注册模块。重复 ID 必须失败，避免配置里两个实现互相覆盖。
     */
    void register(OctantModule module);

    /**
     * 查询当前状态。未注册的 ID 返回 {@link ModuleState#DISABLED}，
     * 而不是 null，减少调用方的空判断。
     */
    ModuleState state(ModuleId id);

    /**
     * 只有 {@link ModuleState#ENABLED} 才算就绪。
     */
    boolean isReady(ModuleId id);

    /**
     * 按依赖拓扑排序后的模块顺序，供诊断与启动日志使用。
     */
    List<ModuleId> order();

    /**
     * 按拓扑序启用全部模块；单个失败不会中断其余模块。
     *
     * <p>仅测试与诊断使用；真实启动由内核在 onEnable 中调用。</p>
     */
    void enableAll();

    /**
     * 按拓扑逆序关闭全部已启用模块，保证依赖方先于被依赖方释放。
     */
    void disableAll();
}
