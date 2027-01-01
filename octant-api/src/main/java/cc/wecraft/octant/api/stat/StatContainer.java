package cc.wecraft.octant.api.stat;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一个玩家或一个独立实体的属性容器。
 *
 * <p>容器只做计算与运行时状态，不直接读写数据库；持久化由
 * {@link StatService} 统一负责。{@code base} 是业务写入的当前基础值，
 * 修饰符是装备、Buff、宝石等来源的临时加成。</p>
 *
 * <p>计算顺序：基础值 → 固定值 → 百分比 → 上下限裁剪。读取结果有缓存，
 * 任何基础值或修饰符变更都会清空缓存；{@link #recalculate()} 用于需要
 * 一次性刷新全部键的场景。</p>
 */
public interface StatContainer {

    /** 当前基础值；未写入时取定义默认值，未注册定义时取 0。 */
    double base(StatKey key);

    /** 计算后的最终值，已按定义上下限裁剪。 */
    double get(StatKey key);

    /**
     * 写入基础值；必须为有限数。越界值会在读取时被定义上下限裁剪。
     */
    void setBase(StatKey key, double value);

    /**
     * 添加或替换一条修饰符；同一幂等身份只保留一条。
     */
    void addModifier(StatModifier modifier);

    /**
     * 移除一条完全匹配的修饰符；不存在返回 {@code false}。
     */
    boolean removeModifier(StatModifier modifier);

    /**
     * 移除某个来源的全部修饰符，返回移除条数；未知来源返回 0。
     */
    int removeModifiers(String source);

    /** 某个属性的修饰符快照，按优先级稳定排序。 */
    List<StatModifier> modifiers(StatKey key);

    /** 当前容器涉及的属性键：已注册定义、已写基础值或已有修饰符的并集。 */
    Set<StatKey> keys();

    /** 清空并重建全部已涉及属性的缓存。 */
    void recalculate();

    /** 全部已涉及属性的最终值快照，按 {@link #keys()} 顺序。 */
    Map<StatKey, Double> snapshot();

    /**
     * 变更修订号：基础值、修饰符或定义变化时递增，用于下游做增量刷新。
     *
     * <p>默认实现对不跟踪变更的自定义容器返回 0；内核容器保证单调递增。
     * 下游可在轮询前后比较该值，只有变化时才读取 {@link #changedKeys()}。</p>
     */
    default long revision() {
        return 0L;
    }

    /**
     * 自上次 {@link #clearChangedKeys()} 起发生变化的属性键。
     *
     * <p>返回不可变快照；默认实现返回空集合。一次写入多个键时会合并记录，
     * 同一键重复变化只保留一次。</p>
     */
    default Set<StatKey> changedKeys() {
        return Set.of();
    }

    /**
     * 清除脏键集合；不会改变 {@link #revision()}，也不影响最终值缓存。
     */
    default void clearChangedKeys() {
    }
}
