package cc.wecraft.octant.api.stat;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 属性服务。
 *
 * <p>按玩家 UUID 缓存 {@link StatContainer}；容器的基础值通过 data 模块持久化，
 * 玩家退出、切服或缓存淘汰时失效。修饰符默认是运行时状态，由装备、Buff 等来源
 * 在玩家进入后重新注册，不随基础值一起持久化，避免重复叠加。</p>
 *
 * <p>所有方法必须在服务端主线程调用；实现内部会同步读写缓存，不做异步计算。</p>
 */
public interface StatService {

    /**
     * 注册或覆盖一个属性定义；已缓存容器只重算并标脏该键，不影响其它键。
     */
    void registerKey(StatDefinition definition);

    /** 注册一个默认定义（基础 0、无上下限）。 */
    default void registerKey(StatKey key) {
        registerKey(StatDefinition.of(key));
    }

    /** 查询属性定义。 */
    Optional<StatDefinition> definition(StatKey key);

    /** 当前已注册的全部属性键。 */
    Set<StatKey> keys();

    /**
     * 注销一个属性定义，并清掉已缓存容器中该键的基础值与修饰符。
     *
     * <p>注销后该键不再出现在 {@link #keys()} 与容器的 {@link StatContainer#keys()}；
     * 已存在的容器会按默认定义重算该键（基础 0、无上下限），并把它标脏。
     * 之前写入的基础值不会在重新注册时恢复，业务需要重新写入。默认实现抛
     * {@link UnsupportedOperationException}，自定义 {@link StatService} 可按需覆盖。</p>
     *
     * @param key 属性键，不能为空
     * @return 被移除的定义；键未注册时为空
     */
    default Optional<StatDefinition> unregisterKey(StatKey key) {
        throw new UnsupportedOperationException("stat key unregistration is not supported");
    }

    /** 获取或加载玩家容器；离线玩家也会从持久化存储读取。 */
    StatContainer container(UUID playerId);

    /** 保存并移除一个玩家的内存容器；下次获取时重新加载。 */
    void invalidate(UUID playerId);

    /** 保存并清空全部内存容器。 */
    void invalidateAll();

    /** 等待属性持久化写入落盘；关服与验收使用。 */
    void flush();

    /**
     * 注册或替换一个属性贡献者。
     *
     * <p>注册后立即对已缓存的容器生效：先移除该来源的全部旧修饰符，再调用
     * {@link StatContributor#contribute(UUID, StatContributionSink)}。同一来源重复
     * 注册等价于替换贡献者，不会叠加。默认实现抛
     * {@link UnsupportedOperationException}，自定义 {@link StatService} 可按需覆盖。</p>
     *
     * @param contributor 贡献者，不能为空
     */
    default void registerContributor(StatContributor contributor) {
        throw new UnsupportedOperationException("stat contributors are not supported");
    }

    /**
     * 注销一个贡献者并移除其来源的全部修饰符。
     *
     * @param source 贡献者来源；不存在时无操作
     */
    default void unregisterContributor(String source) {
        throw new UnsupportedOperationException("stat contributors are not supported");
    }

    /**
     * 重新计算一个玩家的全部贡献者加成。
     *
     * <p>业务在装备、天赋或 Buff 变化后调用：先移除所有已注册贡献者来源的修饰符，
     * 再按注册顺序重新贡献。容器不存在时不会创建；需要新容器请先调用
     * {@link #container(UUID)}。</p>
     *
     * @param playerId 玩家 UUID
     */
    default void refreshContributors(UUID playerId) {
        throw new UnsupportedOperationException("stat contributors are not supported");
    }
}
