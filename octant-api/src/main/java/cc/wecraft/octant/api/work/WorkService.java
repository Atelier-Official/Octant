package cc.wecraft.octant.api.work;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 读条会话服务：推进、查询、取消、标记失败。
 *
 * <p>全部方法必须在 Bukkit 主线程调用。会话按固定间隔推进，完成时发
 * {@link WorkSessionFinishedEvent}；业务监听事件后再决定产出、扣费或返还。
 * 框架不持有业务资源，也不回滚任何东西——需要资源事务请配合 {@code tx}。</p>
 */
public interface WorkService {

    /**
     * 开始一个读条。
     *
     * @throws WorkException 串行键占用、容量满、模块已关闭
     */
    WorkSession begin(WorkSpec spec);

    /** 按会话 ID 查询当前快照；不存在或已终结返回空。 */
    Optional<WorkSession> find(UUID sessionId);

    /** 当前所有活跃会话的快照，按开始顺序。 */
    List<WorkSession> active();

    /** 查询某个串行键上的活跃会话。 */
    Optional<WorkSession> activeAt(String serialKey);

    /** 取消并返回终态快照；不存在抛 {@link WorkReason#UNKNOWN_SESSION}。 */
    WorkSession cancel(UUID sessionId);

    /** 带原因的取消，原因写入完成事件。 */
    WorkSession cancel(UUID sessionId, String reason);

    /** 业务判定失败：结束会话并发 {@link WorkState#FAILED} 事件。 */
    WorkSession fail(UUID sessionId, String reason);

    /** 当前活跃会话数。 */
    int size();
}
