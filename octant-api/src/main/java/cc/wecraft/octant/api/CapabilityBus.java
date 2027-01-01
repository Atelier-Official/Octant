package cc.wecraft.octant.api;

/**
 * 能力总线。
 *
 * <p>模块完成初始化后把服务对象挂到一个稳定的能力位上；下游按能力位取用。
 * 与直接依赖某个实现类相比，能力总线让模块可以热替换、可以在关闭后
 * 立即 revoke，调用方也不会因为实现类改名而编译失败。</p>
 *
 * <p>实现必须线程安全；发布与读取可能发生在不同线程。</p>
 */
public interface CapabilityBus {

    /**
     * 发布能力。重复发布会覆盖旧实现，用于 reload 场景。
     */
    void publish(Capability capability, Object service);

    /**
     * 撤销能力。模块关闭时必须调用，避免下游拿到已失效对象。
     */
    void revoke(Capability capability);

    /**
     * 能力位是否存在。下游判断可选功能时优先用此方法。
     */
    boolean has(Capability capability);

    /**
     * 取能力并按类型校验；不存在返回 null，类型不符抛异常。
     *
     * <p>返回 null 而不是 Optional，是为了让热路径少一层包装；调用方
     * 对可选能力应先用 {@link #has(Capability)} 判断。</p>
     */
    <T> T get(Capability capability, Class<T> type);
}
