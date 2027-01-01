package cc.wecraft.octant.api.tx;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 一次性票据服务。
 *
 * <p>票据是“防重放 + 防过期”的凭证，不冻结资源。消费是原子的：同一 ID 第二个
 * 调用者得到空结果；过期票据既不返回也不消费。实现需在主线程调用。</p>
 */
public interface TicketService {

    /** 为持有者签发一张票据；{@code ttlMillis} 必须为正。 */
    Ticket issue(UUID holder, String businessKey, long ttlMillis, Map<String, String> payload);

    /** 无载荷的签发。 */
    default Ticket issue(UUID holder, String businessKey, long ttlMillis) {
        return issue(holder, businessKey, ttlMillis, Map.of());
    }

    /** 查看但不消费；过期返回空。 */
    Optional<Ticket> peek(String ticketId);

    /** 原子消费；票据不属于该持有者、已过期或已消费时返回空。 */
    Optional<Ticket> consume(String ticketId, UUID holder);

    /**
     * 原子消费并返回结构化结果；失败原因可区分，便于业务给出精确提示。
     *
     * <p>成功时票据已从池中移除；失败时不会消费票据。</p>
     */
    ConsumeResult consumeResult(String ticketId, UUID holder);

    /** 当前在库票据数（含尚未清理的过期票据）。 */
    int size();

    /** 清理过期票据，返回清理条数。 */
    int purgeExpired();

    /**
     * 按业务键吊销所有未消费票据，返回吊销条数。
     *
     * <p>业务主动作废时使用：报价取消、会话关闭、活动结束都可一次清掉同键凭证，
     * 不必等 TTL。已消费或已过期的票据不在库中，不计入返回值。</p>
     */
    int revoke(String businessKey);

    /**
     * 按持有者与业务键吊销未消费票据，返回吊销条数。
     *
     * <p>只影响该持有者同键票据，不会误伤其他玩家对同一配方的报价。</p>
     */
    int revoke(UUID holder, String businessKey);
}
