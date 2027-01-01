package cc.wecraft.octant.api.data;

import java.util.Optional;
import java.util.UUID;

/**
 * 按玩家 UUID 读写的便捷仓储。
 *
 * <p>它等价于把 UUID 的字符串形式作为 ID，但把领域里最常见的
 * “玩家数据”单独命名，避免每个插件都自己写一层 UUID 转换。玩家退出时
 * 不需要手动清理缓存；清理策略由 data 模块统一处理。</p>
 *
 * <p><strong>线程模型：非线程安全，只允许主服务器线程调用。</strong>
 * 所有方法直接委托 {@link Repository}，禁止从异步线程读写。</p>
 */
public interface PlayerDataStore<T> {

    /** 按玩家 UUID 查找。仅主服务器线程调用。 */
    Optional<T> find(UUID player);

    /** 保存或覆盖玩家数据。仅主服务器线程调用。 */
    void save(UUID player, T value);

    /** 删除玩家数据。仅主服务器线程调用。 */
    boolean delete(UUID player);
}
