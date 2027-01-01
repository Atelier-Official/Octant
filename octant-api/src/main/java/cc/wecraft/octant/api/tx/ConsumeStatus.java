package cc.wecraft.octant.api.tx;

/** 票据消费的结构化结果。 */
public enum ConsumeStatus {

    /** 消费成功，票据已从池中移除。 */
    OK,

    /** 票据不存在（ID 为空或从未签发）。 */
    NOT_FOUND,

    /** 票据已过期。 */
    EXPIRED,

    /** 票据已被其他调用消费。 */
    CONSUMED,

    /** 票据属于其他持有者。 */
    HOLDER_MISMATCH
}
