package cc.wecraft.octant.api.attribute;

/**
 * 原生属性桥接失败：玩家离线、实体没有目标属性或传入非法数值。
 *
 * <p>这是一层薄包装，不把 Bukkit 的 {@code AttributeInstance} 暴露给下游。
 * 调用方按 {@link Reason} 分支处理；框架不会替业务吞掉离线玩家。</p>
 */
public final class AttributeException extends RuntimeException {

    public enum Reason {
        /** 目标玩家当前不在线，无法读写原生属性。 */
        PLAYER_OFFLINE,
        /** 当前服务端没有该属性，或实体不支持该属性。 */
        ATTRIBUTE_UNAVAILABLE,
        /** 传入的数值不是有限数。 */
        ILLEGAL_VALUE,
        /** 当前平台能力位不允许写原生属性；26.2/26.3 compat 模式会返回此原因。 */
        ATTRIBUTE_APPLY_DISABLED
    }

    private final Reason reason;

    public AttributeException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
