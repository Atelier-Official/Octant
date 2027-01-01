package cc.wecraft.octant.internal.data;

import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.PlayerDataStore;
import cc.wecraft.octant.api.data.Repository;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 单个数据域的仓储工厂。
 *
 * <p>仓储按名称缓存，保证同一域内重复调用 {@code repository()} 得到同一份
 * 内存缓存。类型或 codec 变更会直接拒绝，不静默替换：这通常意味着两个
 * 调用方对同一个表有不同理解，继续跑只会产生难以恢复的数据错位。</p>
 */
final class SimpleDataStore implements DataStore {

    private static final Pattern REPOSITORY_NAME = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    private final SimpleDataService service;
    private final DataDomain domain;
    private final Map<String, SimpleRepository<?, ?>> repositories = new HashMap<>();

    SimpleDataStore(SimpleDataService service, DataDomain domain) {
        this.service = service;
        this.domain = domain;
    }

    @Override
    public DataDomain domain() {
        return domain;
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized <T, ID> Repository<T, ID> repository(String name, Class<T> type, Codec<T> codec) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(codec, "codec");
        if (!REPOSITORY_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "invalid repository name: " + name + " (expected [a-z0-9][a-z0-9_.-]{0,63})");
        }
        service.threadGuard().check("repository", domain, name);
        SimpleRepository<?, ?> existing = repositories.get(name);
        if (existing != null) {
            if (existing.type() != type) {
                throw new DataException("repository " + domain + '/' + name
                        + " already bound to " + existing.type().getName()
                        + ", cannot rebind to " + type.getName());
            }
            if (existing.codec() != codec) {
                throw new DataException("repository " + domain + '/' + name
                        + " already has a different codec instance");
            }
            return (Repository<T, ID>) existing;
        }
        SimpleRepository<T, ID> repository = new SimpleRepository<>(service, service.threadGuard(), domain, name,
                type, codec, service.logger(), service.cacheMaxEntries());
        repositories.put(name, repository);
        return repository;
    }

    /** 诊断用：本域各仓储的缓存条目数，形如 {@code domain/repo=3}。 */
    synchronized String cacheSummary() {
        StringBuilder summary = new StringBuilder();
        for (Map.Entry<String, SimpleRepository<?, ?>> entry : repositories.entrySet()) {
            if (summary.length() > 0) {
                summary.append(", ");
            }
            summary.append(domain.namespace()).append('/').append(entry.getKey())
                    .append('=').append(entry.getValue().cachedEntries());
        }
        return summary.toString();
    }

    @Override
    public <T> PlayerDataStore<T> players(Class<T> type, Codec<T> codec) {
        Repository<T, java.util.UUID> repository = repository("player", type, codec);
        return new SimplePlayerDataStore<>(repository);
    }

    @Override
    public void flush() {
        service.flush(domain);
    }
}
