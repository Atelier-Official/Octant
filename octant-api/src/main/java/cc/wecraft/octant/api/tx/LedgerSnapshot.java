package cc.wecraft.octant.api.tx;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 账本句柄的只读快照：业务可据此查询、审计与恢复。
 *
 * <p>{@code plan} 在 {@code OPEN} 时为空，{@code SETTLED} 后为最后一次结算计划。
 * 快照不携带背包内容，恢复所需的实体数据仍由实现持久化。</p>
 *
 * @param handleId   句柄 ID
 * @param holder     持有者
 * @param businessKey 业务幂等键；空串表示未提供
 * @param state      当前状态
 * @param resources  原始资源行
 * @param plan       结算计划；{@code OPEN} 时为空
 * @param createdAt  创建时间，epoch 毫秒
 * @param updatedAt  最近状态变更时间，epoch 毫秒
 */
public record LedgerSnapshot(UUID handleId, UUID holder, String businessKey, LedgerState state,
                             List<ResourceLine> resources, SettlementPlan plan,
                             long createdAt, long updatedAt) {

    public LedgerSnapshot {
        handleId = Objects.requireNonNull(handleId, "handleId");
        holder = Objects.requireNonNull(holder, "holder");
        businessKey = Objects.requireNonNullElse(businessKey, "").trim();
        state = Objects.requireNonNull(state, "state");
        resources = List.copyOf(Objects.requireNonNull(resources, "resources"));
    }

    /** 用快照重建原始请求。 */
    public LedgerRequest request() {
        return new LedgerRequest(holder, businessKey, resources);
    }

    /** 是否已提交或已回滚。 */
    public boolean terminal() {
        return state == LedgerState.COMMITTED || state == LedgerState.ROLLED_BACK;
    }
}
