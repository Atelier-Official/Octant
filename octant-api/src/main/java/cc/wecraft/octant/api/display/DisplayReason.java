package cc.wecraft.octant.api.display;

/**
 * 展示失败原因。
 */
public enum DisplayReason {

    /** 模块已关闭或未启用。 */
    DISABLED,
    /** 位置没有世界，或世界已卸载。 */
    WORLD_MISSING,
    /** 活跃展示达到上限。 */
    CAPACITY_EXCEEDED,
    /** 句柄不存在或已移除。 */
    UNKNOWN_HANDLE,
    /** 当前服务端版本不支持该展示实体。 */
    UNSUPPORTED
}
