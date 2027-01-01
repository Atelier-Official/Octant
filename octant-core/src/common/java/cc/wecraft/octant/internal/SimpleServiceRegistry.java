package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ServiceRegistry;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按类型索引的服务表默认实现。
 *
 * <p>键是接口的 {@link Class} 对象，而不是字符串名。好处是编译期就能
 * 约束类型，调用方写错类型会直接编译失败，不需要等到运行期。</p>
 */
public final class SimpleServiceRegistry implements ServiceRegistry {

    /** 服务接口 -> 实现实例。 */
    private final Map<Class<?>, Object> services = new ConcurrentHashMap<>();

    /**
     * 注册服务；同类型重复注册时覆盖，供 reload 使用。
     */
    @Override
    public <T> void register(Class<T> type, T service) {
        services.put(type, service);
    }

    @Override
    public <T> void unregister(Class<T> type) {
        services.remove(type);
    }

    /**
     * 查找服务；不存在返回空 Optional，让调用方显式处理缺失。
     */
    @Override
    public <T> Optional<T> find(Class<T> type) {
        Object value = services.get(type);
        if (value == null) {
            return Optional.empty();
        }
        return Optional.of(type.cast(value));
    }
}
