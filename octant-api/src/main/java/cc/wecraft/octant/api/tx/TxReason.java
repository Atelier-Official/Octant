package cc.wecraft.octant.api.tx;

/** 事务失败的结构化原因，业务据此决定提示与降级。 */
public enum TxReason {

    /** 玩家不在线，无法操作背包或经济。 */
    OFFLINE,

    /** 物品不足。 */
    MISSING_ITEM,

    /** 余额不足或经济后端不可用。 */
    INSUFFICIENT_FUNDS,

    /** 票据不存在。 */
    UNKNOWN_TICKET,

    /** 票据已过期。 */
    EXPIRED_TICKET,

    /** 票据不属于该玩家。 */
    TICKET_HOLDER_MISMATCH,

    /** 票据已被消费（重复提交）。 */
    TICKET_CONSUMED,

    /** 句柄状态不允许当前操作。 */
    ILLEGAL_STATE,

    /** 提交时释放资源失败（例如背包已满）。 */
    RELEASE_FAILED,

    /** 票据池达到上限。 */
    CAPACITY_EXCEEDED,

    /** 当前实现不支持该资源类型或环境。 */
    UNSUPPORTED,

    /** 同一持有者与业务键已有未终结句柄，拒绝重复冻结。 */
    DUPLICATE,

    /** 句柄 ID 不存在或没有可恢复的持久化记录。 */
    UNKNOWN_HANDLE
}
