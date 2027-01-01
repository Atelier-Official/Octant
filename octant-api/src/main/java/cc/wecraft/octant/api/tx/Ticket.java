package cc.wecraft.octant.api.tx;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 一次性凭证：把“已经算好、还没执行”的业务快照固定下来。
 *
 * <p>典型用法是报价：业务算出卖价、成功率、材料清单，签发一张票据；玩家确认时
 * 用票据换执行，避免用“重新计算一次”代替“当时看到的那一版”。票据本身不冻结
 * 资源，也不理解业务字段，业务载荷放在 {@link #payload()}。</p>
 *
 * @param id          票据 ID，全局唯一
 * @param holder      所属玩家
 * @param businessKey 业务幂等键
 * @param issuedAt    签发时间，epoch 毫秒
 * @param expiresAt   过期时间，epoch 毫秒
 * @param payload     业务载荷，只放字符串
 */
public record Ticket(String id, UUID holder, String businessKey,
                     long issuedAt, long expiresAt, Map<String, String> payload) {

    public Ticket {
        id = Objects.requireNonNullElse(id, "").trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("ticket id must not be blank");
        }
        holder = Objects.requireNonNull(holder, "holder");
        businessKey = Objects.requireNonNullElse(businessKey, "").trim();
        payload = Map.copyOf(Objects.requireNonNull(payload, "payload"));
    }

    public boolean expired(long nowMillis) {
        return nowMillis >= expiresAt;
    }

    public long remainingMillis(long nowMillis) {
        return Math.max(0, expiresAt - nowMillis);
    }
}
