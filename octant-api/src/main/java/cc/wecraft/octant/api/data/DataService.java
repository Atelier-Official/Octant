package cc.wecraft.octant.api.data;

/**
 * 数据服务。
 *
 * <p>这是 data 模块唯一对外的入口。业务通过数据域拿到仓储，不接触
 * Connection、SQL、线程池或文件路径；data 模块关闭时服务从服务表移除，
 * 下游应在启用期缓存 {@code Repository}，不要在每个 tick 里 find 服务。</p>
 *
 * <p>生命周期约定：</p>
 * <ul>
 *   <li>模块启用后 {@link #store(DataDomain)} 才可用；</li>
 *   <li>写操作异步落盘，{@link #flush()} 是崩溃恢复的耐久边界；</li>
 *   <li>模块关闭时由 data 模块调用 flush 并关闭内部连接，下游不得继续使用仓储。</li>
 * </ul>
 *
 * <p>线程约定：</p>
 * <ul>
 *   <li>{@link #store(DataDomain)}、{@link DataStore} 及 {@link Repository}
 *       非线程安全，只允许主服务器线程调用；</li>
 *   <li>{@link #flush()} 与 {@link DataStore#flush()} 可在任意线程调用，
 *       实现会避免写线程自等待；</li>
 *   <li>{@link #migrate()} 只在启动/维护的主线程阶段调用。</li>
 * </ul>
 */
public interface DataService {

    /** 获取或创建域；域对象相等即可复用同一实例。仅主服务器线程调用。 */
    DataStore store(DataDomain domain);

    /**
     * 等待所有已提交的写操作落盘，并把失败抛给调用方。
     *
     * <p>可在任意线程（含异步线程）调用；不要在异步写线程内部调用，
     * 实现会检测并避免自等待。</p>
     */
    void flush();

    /** 重新执行结构迁移；正常启动由模块自动调用一次。仅主服务器线程调用。 */
    void migrate();
}
