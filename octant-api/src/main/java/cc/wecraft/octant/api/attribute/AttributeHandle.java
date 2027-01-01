package cc.wecraft.octant.api.attribute;

import org.bukkit.NamespacedKey;

import java.util.List;
import java.util.UUID;

/**
 * 一个原生属性的只读/受控写入句柄。
 *
 * <p>只暴露“目标玩家 + 来源键 + 数值”，不暴露 Bukkit 的
 * {@code AttributeInstance}、修饰符类型或 Registry 键名。1.21 与 26 的
 * 属性命名差异留在 Octant 内部，下游不需要做版本分支。</p>
 *
 * <p>全部方法必须在服务端主线程调用，且只对在线玩家生效。</p>
 */
public interface AttributeHandle {

    /** 归一化后的属性键，例如 {@code max_health}、{@code movement_speed}。 */
    String key();

    /**
     * 原生基础值；不含任何修饰符。
     *
     * @throws AttributeException 玩家离线或服务端没有该属性
     */
    double base(UUID player);

    /**
     * 以固定值修饰符写入目标值；同一来源键重复调用会替换旧值，不叠加。
     *
     * <p>只写 {@code ADD_NUMBER} 修饰符，不改变原生基础值，因此移除后
     * 服务端会自然回落到基础值。</p>
     *
     * @throws AttributeException 玩家离线、属性不可用或数值非有限
     */
    void apply(UUID player, NamespacedKey source, double value);

    /**
     * 移除本来源键写入的修饰符；不存在时静默返回。
     *
     * @throws AttributeException 玩家离线或属性不可用
     */
    void remove(UUID player, NamespacedKey source);

    /**
     * 当前属性上不是由本句柄写入的修饰符来源，用于探测 AttributePlus、
     * SX-Attribute 等第三方是否在同一属性上重复加成。
     *
     * <p>同一服务实例内，同一属性由 {@link AttributeService#find(String)}
     * 返回同一句柄；句柄在本次运行期内记录自己的来源。服务重启或重新加载
     * 后记录丢失，旧来源会被视为 foreign。</p>
     *
     * <p>返回的是修饰符携带的 {@link NamespacedKey}；旧式只带 UUID 的修饰符
     * 会以 {@code legacy:<uuid>} 形式呈现。顺序按服务端修饰符集合顺序。</p>
     *
     * @throws AttributeException 玩家离线或属性不可用
     */
    List<NamespacedKey> foreignModifiers(UUID player);
}
