package cc.wecraft.octant.api.work;

/**
 * 读条失败的机器可读原因。
 */
public enum WorkReason {

    /** 同一串行键已有会话在跑。 */
    BUSY,
    /** 活跃会话达到上限。 */
    CAPACITY_EXCEEDED,
    /** 会话不存在或已是终态。 */
    UNKNOWN_SESSION,
    /** 调用时机不合法，例如模块已关闭、非主线程。 */
    ILLEGAL_STATE
}
