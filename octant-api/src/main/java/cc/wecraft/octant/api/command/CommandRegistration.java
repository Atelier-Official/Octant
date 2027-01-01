package cc.wecraft.octant.api.command;

/**
 * 一次注册的句柄。
 *
 * <p>下游插件在 onDisable 里调用 {@link #unregister()}，或在注册时把插件名作为
 * owner 传给管理器，让管理器在 PluginDisableEvent 时自动回收。重复调用
 * unregister 是幂等的。</p>
 */
public interface CommandRegistration {

    CommandSpec spec();

    /** 注册时声明的 owner；用于按插件批量回收。 */
    String owner();

    /** 已经注销后返回 false。 */
    boolean active();

    /** 从服务端命令表移除根命令与别名；幂等。 */
    void unregister();
}
