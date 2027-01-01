package cc.wecraft.octant.api;

import java.util.Optional;

/**
 * 按类型索引的服务表。
 *
 * <p>能力总线解决“模块级能力是否可用”，服务表解决“具体接口拿哪个实现”。
 * 两者分开，避免把所有服务都塞进一个字符串键的大 Map。</p>
 */
public interface ServiceRegistry {

    /**
     * 注册服务实现。同一类型重复注册视为覆盖，便于 reload。
     */
    <T> void register(Class<T> type, T service);

    /**
     * 注销服务；模块关闭时必须调用，避免下游拿到已释放对象。
     */
    <T> void unregister(Class<T> type);

    /**
     * 查找服务。可选依赖应使用此方法，缺失时走降级路径。
     */
    <T> Optional<T> find(Class<T> type);

    /**
     * 必需服务：缺失时抛 {@link IllegalStateException}，让启动期尽早暴露问题。
     */
    default <T> T require(Class<T> type) {
        return find(type).orElseThrow(() ->
                new IllegalStateException("service not available: " + type.getName()));
    }
}
