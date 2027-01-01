package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.PlayerDataStore;
import cc.wecraft.octant.api.data.Repository;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 把 UUID 转成仓储 ID 的薄适配。
 *
 * <p>不缓存玩家数据生命周期、不做登录/退出自动清理：这些属于具体业务
 * 的数据域策略，核心只保证 UUID 到字符串的转换稳定。后续如果加入
 * “退出即 flush”，应通过事件订阅而不是在仓储内部猜玩家状态。</p>
 */
final class SimplePlayerDataStore<T> implements PlayerDataStore<T> {

    private final Repository<T, UUID> repository;

    SimplePlayerDataStore(Repository<T, UUID> repository) {
        this.repository = repository;
    }

    @Override
    public Optional<T> find(UUID player) {
        return repository.find(Objects.requireNonNull(player, "player"));
    }

    @Override
    public void save(UUID player, T value) {
        repository.save(Objects.requireNonNull(player, "player"), value);
    }

    @Override
    public boolean delete(UUID player) {
        return repository.delete(Objects.requireNonNull(player, "player"));
    }
}
