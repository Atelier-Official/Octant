package cc.wecraft.octant.api.attribute;

import java.util.Optional;

/**
 * 原生属性注册表抽象。
 *
 * <p>只提供“按名称查找 + 两个常用句柄”，不暴露 Bukkit 的
 * {@code Attribute}、{@code AttributeInstance} 或修饰符枚举。下游可选
 * 应用（例如生命上限、移动速度）应优先使用本服务，而不是自己读
 * {@code Registry} 或反射属性键。</p>
 *
 * <p>属性键接受 {@code max_health}、{@code minecraft:max_health}、
 * {@code generic.max_health} 等常见写法；大小写、连字符与命名空间会被归一化。</p>
 *
 * <p>同一服务实例内，同一属性重复调用 {@link #find(String)} 返回同一句柄；
 * 句柄内记录的来源因此在本次运行期内保持连续。服务重启或重新加载后记录丢失，
 * 需要跨重启识别自身来源的下游应自行持久化来源键。</p>
 */
public interface AttributeService {

    /** 按名称查找属性句柄；服务端不支持时返回空。 */
    Optional<AttributeHandle> find(String key);

    /** 生命上限句柄；服务端不支持时抛 {@link AttributeException}。 */
    default AttributeHandle maxHealth() {
        return find("max_health").orElseThrow(() -> new AttributeException(
                AttributeException.Reason.ATTRIBUTE_UNAVAILABLE,
                "max_health attribute is not available on this server"));
    }

    /** 移动速度句柄；服务端不支持时抛 {@link AttributeException}。 */
    default AttributeHandle movementSpeed() {
        return find("movement_speed").orElseThrow(() -> new AttributeException(
                AttributeException.Reason.ATTRIBUTE_UNAVAILABLE,
                "movement_speed attribute is not available on this server"));
    }
}
