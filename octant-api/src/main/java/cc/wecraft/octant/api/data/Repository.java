package cc.wecraft.octant.api.data;

import java.util.List;
import java.util.Optional;

/**
 * 一个数据仓储。
 *
 * <p>ID 由业务决定，核心只要求它的 {@link Object#toString()} 稳定：
 * UUID、字符串、数字都可以，但不允许在 id 的 toString 里放随机数。
 * 写操作先更新内存缓存，再异步落盘；调用方不能在 {@code save()} 返回后
 * 假设数据已经写入磁盘，关服或关键节点必须走
 * {@link DataService#flush()}。</p>
 *
 * <p><strong>线程模型：非线程安全，只允许主服务器线程调用。</strong>
 * {@code find()} 命中缓存是 O(1) 内存读取，未命中可能同步读库阻塞；
 * {@code save()}/{@code delete()} 只更新内存缓存并提交到异步写队列，真正
 * 落盘发生在 data 模块的单写线程。禁止从异步线程调用 {@code find/save/delete/list}；
 * 需要异步清理或批量处理时，应先在主线程快速快照/修改，或用调度器切回主线程。
 * 数据模块会在 {@code warn}/{@code strict} 模式下检测越界调用（见
 * {@code docs/20-数据模块.md}）。</p>
 *
 * @param <T>  值类型
 * @param <ID> 业务 ID 类型
 */
public interface Repository<T, ID> {

    /** 按 ID 查找；不存在返回 {@link Optional#empty()}。仅主服务器线程调用。 */
    Optional<T> find(ID id);

    /** 保存或覆盖；重复 ID 不报错。仅主服务器线程调用。 */
    void save(ID id, T value);

    /**
     * 删除；返回调用前是否在缓存中存在。仅主服务器线程调用。
     *
     * <p>如果条目只存在于磁盘、尚未被读过，返回值可能是 false，但删除
     * 语句仍会执行。调用方不应把返回值当作“数据库里一定没有”的证明。</p>
     */
    boolean delete(ID id);

    /** 列出当前仓储的全部值，按 ID 字符串升序。仅主服务器线程调用。 */
    List<T> list();
}
