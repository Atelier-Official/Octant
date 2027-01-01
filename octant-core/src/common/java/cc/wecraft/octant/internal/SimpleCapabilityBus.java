package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.CapabilityBus;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 能力总线的默认实现。
 *
 * <p>选择 {@link ConcurrentHashMap} 而不是加锁的 HashMap：能力发布/读取发生在
 * 启动期和 reload 期，并发度低但要求跨线程可见；ConcurrentHashMap 的读写
 * 都不需要全局锁，也不会在遍历时抛 ConcurrentModificationException。</p>
 *
 * <p>这里是内核内部实现，不对外暴露；下游只依赖 {@link CapabilityBus} 接口。</p>
 */
public final class SimpleCapabilityBus implements CapabilityBus {

    /** 能力位 -> 服务对象；value 允许为任意非空对象。 */
    private final Map<Capability, Object> services = new ConcurrentHashMap<>();

    /**
     * 发布能力；同一能力位重复发布时后写覆盖先写，用于模块 reload。
     */
    @Override
    public void publish(Capability capability, Object service) {
        services.put(capability, service);
    }

    /**
     * 撤销能力；模块关闭时必须调用，避免下游继续拿到已释放的对象。
     */
    @Override
    public void revoke(Capability capability) {
        services.remove(capability);
    }

    @Override
    public boolean has(Capability capability) {
        return services.containsKey(capability);
    }

    /**
     * 取能力并做运行时类型校验。
     *
     * <p>不用泛型强转，而是 {@link Class#cast(Object)}，这样类型不匹配时会抛出
     * 带具体类型的 ClassCastException 信息，诊断更容易。</p>
     */
    @Override
    public <T> T get(Capability capability, Class<T> type) {
        Object value = services.get(capability);
        if (value == null) {
            return null;
        }
        if (!type.isInstance(value)) {
            throw new IllegalStateException("capability " + capability
                    + " is not a " + type.getName());
        }
        return type.cast(value);
    }
}
