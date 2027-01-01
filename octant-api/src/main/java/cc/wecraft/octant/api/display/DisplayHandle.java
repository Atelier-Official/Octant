package cc.wecraft.octant.api.display;

import java.util.UUID;

/**
 * 一条已创建展示实体的句柄。
 *
 * <p>句柄本身不持有可变实体引用，{@link #alive()} 每次重新检查；实体被外部
 * 移除、世界卸载或玩家清理后会变为 {@code false}，业务应以此为准。</p>
 */
public interface DisplayHandle {

    /** 业务侧句柄 ID，与实体 ID 无关。 */
    UUID id();

    /** 服务端实体 ID，便于排查。 */
    int entityId();

    /** 实体是否仍然有效。 */
    boolean alive();

    /** 移除实体；幂等，已移除返回 {@code false}。 */
    boolean remove();
}
