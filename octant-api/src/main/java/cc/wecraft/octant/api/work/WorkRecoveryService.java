package cc.wecraft.octant.api.work;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 读条恢复视图：列出本次启动从持久化存储恢复的活跃会话。
 *
 * <p>这些会话已经进入 {@link WorkService#active()}，会和正常会话一样继续推进。
 * 业务可在启动后读取本视图，判断是否需要补发提示、重新绑定 UI 或做幂等核对；
 * 框架不会为恢复会话补发 {@link WorkSessionStartedEvent}，避免业务把旧会话当成新请求。</p>
 *
 * <p>全部方法在主线程调用。</p>
 */
public interface WorkRecoveryService {

    /** 本次启动恢复的会话快照，按开始顺序；没有则返回空列表。 */
    List<WorkSession> recovered();

    /** 本次启动恢复的会话数量。 */
    int recoveredCount();

    /** 按会话 ID 查询恢复快照；不存在返回空。 */
    Optional<WorkSession> findRecovered(UUID sessionId);
}
