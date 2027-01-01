package cc.wecraft.octant.api.stat;

import java.util.UUID;

/**
 * 属性贡献者扩展点。
 *
 * <p>贡献者把自身业务来源的加成交给 Octant：装备、天赋、Buff 等业务在玩家进入
 * 或刷新时调用 {@link StatService#registerContributor(StatContributor)} 注册一个
 * 贡献者，Octant 在容器创建、显式刷新时回调 {@link #contribute(UUID, StatContributionSink)}
 * 并把结果写成带固定来源的 {@link StatModifier}。业务不需要持有容器或修饰符表。</p>
 *
 * <p>{@link #source()} 是修饰符来源，也是幂等键的一部分。同一个来源在一次刷新中
 * 只能保留一条同属性、同计算方式的修饰符；贡献者若有多件装备，应先在
 * {@link StatContributionSink} 内自行汇总，再提交一条。来源必须是稳定的小写
 * 前缀，例如 {@code aetheris.equip}，长度 1–96，只允许
 * {@code a-z0-9_.:-}。</p>
 *
 * <p>回调在主线程执行，应保持短小；不得在回调内再次调用
 * {@link StatService#container(UUID)} 或修改容器，否则可能造成重入与重复计算。
 * 抛出运行时异常的贡献者会被跳过，本次已提交的加成不会部分写入。</p>
 *
 * @see StatService#registerContributor(StatContributor)
 * @see StatService#refreshContributors(UUID)
 * @since 1.2.0
 */
public interface StatContributor {

    /**
     * 稳定来源前缀，同时作为修饰符的 {@code source}。
     *
     * <p>同一来源的修饰符由 Octant 统一清理和重建；业务不要用同一个来源注册
     * 两个贡献者。</p>
     */
    String source();

    /**
     * 为指定玩家提交属性加成。
     *
     * @param player 玩家 UUID，不要求在线
     * @param sink   收集器；只在本方法返回后由 Octant 一次性写入容器
     */
    void contribute(UUID player, StatContributionSink sink);
}
