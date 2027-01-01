package cc.wecraft.octant.bench;

import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.PlayerDataStore;
import cc.wecraft.octant.api.data.Repository;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 纯内存 {@link DataService} 替身：按域与玩家保存编解码后的 payload，
 * 用于测量 {@code SimpleStatService} 的容器 LRU 缓存命中路径，不触碰磁盘/网络。
 *
 * <p>只实现 {@code players()}；{@code repository()} 显式抛错，避免被误用为通用替身。</p>
 */
final class BenchDataService implements DataService {

    private final Map<String, Map<UUID, String>> payloads = new HashMap<>();
    private int finds;
    private int saves;
    private int deletes;

    @Override
    public DataStore store(DataDomain domain) {
        return new DataStore() {
            @Override
            public DataDomain domain() {
                return domain;
            }

            @Override
            public <T, ID> Repository<T, ID> repository(String name, Class<T> type, Codec<T> codec) {
                throw new UnsupportedOperationException("BenchDataService only supports players()");
            }

            @Override
            public <T> PlayerDataStore<T> players(Class<T> type, Codec<T> codec) {
                return new PlayerDataStore<>() {
                    @Override
                    public Optional<T> find(UUID player) {
                        finds++;
                        String payload = payloads.getOrDefault(domain.namespace(), Map.of()).get(player);
                        return payload == null
                                ? Optional.empty()
                                : Optional.of(codec.decode(payload));
                    }

                    @Override
                    public void save(UUID player, T value) {
                        saves++;
                        payloads.computeIfAbsent(domain.namespace(), ignored -> new HashMap<>())
                                .put(player, codec.encode(value));
                    }

                    @Override
                    public boolean delete(UUID player) {
                        deletes++;
                        Map<UUID, String> byPlayer = payloads.get(domain.namespace());
                        return byPlayer != null && byPlayer.remove(player) != null;
                    }
                };
            }

            @Override
            public void flush() {
                BenchDataService.this.flush();
            }
        };
    }

    @Override
    public void flush() {
    }

    @Override
    public void migrate() {
    }

    int finds() {
        return finds;
    }

    int saves() {
        return saves;
    }

    int deletes() {
        return deletes;
    }
}
