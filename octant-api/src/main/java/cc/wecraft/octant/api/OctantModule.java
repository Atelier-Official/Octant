package cc.wecraft.octant.api;

import java.util.Set;

/**
 * 一个可启停模块的最小生命周期契约。
 *
 * <p>设计目标是“薄内核、模块长肉”：内核只负责排序、调用生命周期、
 * 发布能力，不替模块执行业务逻辑。因此接口本身刻意保持很小。</p>
 *
 * <p>约束：</p>
 * <ul>
 *   <li>{@link #onLoad()} 只做轻量注册，不打开连接、不读大文件；</li>
 *   <li>{@link #onEnable()} 才做真正的初始化；</li>
 *   <li>任何模块抛异常，只把自己标记为 FAILED，内核继续启动其他模块；</li>
 *   <li>模块不得在 {@link #onDisable()} 之后再发布能力。</li>
 * </ul>
 */
public interface OctantModule {

    /**
     * 模块唯一 ID。注册时用于去重、排序和诊断。
     */
    ModuleId id();

    /**
     * 声明依赖。内核按拓扑序加载；缺失依赖会直接报错，避免半初始化状态。
     *
     * <p>默认无依赖，适合 P0 的空模块和独立工具模块。</p>
     */
    default Set<ModuleId> dependencies() {
        return Set.of();
    }

    /**
     * 轻量加载阶段：只允许注册元数据、校验配置键是否存在。
     */
    default void onLoad() {
    }

    /**
     * 启用阶段：读取配置、建立连接、向能力总线发布服务。
     */
    default void onEnable() {
    }

    /**
     * 关闭阶段：释放线程、连接、文件句柄；失败也不能阻止其他模块关闭。
     */
    default void onDisable() {
    }

    /**
     * 热重载：默认用“先关后开”保证状态干净。
     *
     * <p>有增量重载能力的模块可以覆写此方法，但必须自行保证失败回滚。</p>
     */
    default void onReload() {
        onDisable();
        onEnable();
    }
}
