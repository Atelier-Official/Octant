package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.PlayerDataStore;
import cc.wecraft.octant.api.data.Repository;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 纯内存的 {@link DataService} 替身：按域与玩家保存编解码后的文本 payload，
 * 便于在不碰磁盘、不依赖 Bukkit 的前提下测试 stat / tx 的持久化边界。
 */
public final class InMemoryDataService implements DataService {

    private final Map<DataDomain, Map<UUID, String>> payloads = new LinkedHashMap<>();
    private int flushes;
    private int saves;
    private int deletes;
    private int migrates;

    @Override
    public DataStore store(DataDomain domain) {
        return new DataStore() {
            @Override
            public DataDomain domain() {
                return domain;
            }

            @Override
            public <T, ID> Repository<T, ID> repository(String name, Class<T> type, Codec<T> codec) {
                throw new UnsupportedOperationException("repository() not used by stat tests");
            }

            @Override
            public <T> PlayerDataStore<T> players(Class<T> type, Codec<T> codec) {
                return new PlayerDataStore<>() {
                    @Override
                    public Optional<T> find(UUID player) {
                        String payload = raw(domain, player);
                        return payload == null ? Optional.empty() : Optional.of(codec.decode(payload));
                    }

                    @Override
                    public void save(UUID player, T value) {
                        putRaw(domain, player, codec.encode(value));
                        saves++;
                    }

                    @Override
                    public boolean delete(UUID player) {
                        boolean removed = deleteRaw(domain, player);
                        if (removed) {
                            deletes++;
                        }
                        return removed;
                    }
                };
            }

            @Override
            public void flush() {
                InMemoryDataService.this.flush();
            }
        };
    }

    @Override
    public void flush() {
        flushes++;
    }

    @Override
    public void migrate() {
        migrates++;
    }

    public String raw(DataDomain domain, UUID player) {
        Map<UUID, String> byPlayer = payloads.get(domain);
        return byPlayer == null ? null : byPlayer.get(player);
    }

    public void putRaw(DataDomain domain, UUID player, String payload) {
        payloads.computeIfAbsent(domain, ignored -> new LinkedHashMap<>()).put(player, payload);
    }

    public boolean deleteRaw(DataDomain domain, UUID player) {
        Map<UUID, String> byPlayer = payloads.get(domain);
        return byPlayer != null && byPlayer.remove(player) != null;
    }

    public int flushes() {
        return flushes;
    }

    public int saves() {
        return saves;
    }

    public int deletes() {
        return deletes;
    }

    public int migrates() {
        return migrates;
    }
}
