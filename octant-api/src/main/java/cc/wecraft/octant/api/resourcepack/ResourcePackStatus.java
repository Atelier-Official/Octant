package cc.wecraft.octant.api.resourcepack;

/**
 * 资源包构建状态。
 *
 * <p>只描述 ZIP 是否成功写出，不表示客户端已经加载或玩家已经接受资源包。</p>
 */
public enum ResourcePackStatus {

    /** ZIP 已写出，可通过路径或 SHA-1 交付。 */
    BUILT,

    /** 写出失败；{@link ResourcePackHandle#message()} 给出原因。 */
    FAILED
}
