package cc.wecraft.octant.api.tx;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 一次事务的资源请求。
 *
 * <p>{@code businessKey} 是业务侧幂等键，例如 {@code craft:<session>}。同一持有者、
 * 同一键的重复请求不应产生两份冻结；去重由业务或 {@link TicketService} 保证，
 * 账本只如实执行。</p>
 */
public record LedgerRequest(UUID holder, String businessKey, List<ResourceLine> resources) {

    public LedgerRequest {
        holder = Objects.requireNonNull(holder, "holder");
        businessKey = Objects.requireNonNullElse(businessKey, "").trim();
        resources = List.copyOf(Objects.requireNonNull(resources, "resources"));
        if (resources.isEmpty()) {
            throw new IllegalArgumentException("ledger request must contain at least one resource");
        }
    }

    public static LedgerRequest of(UUID holder, String businessKey, ResourceLine... resources) {
        return new LedgerRequest(holder, businessKey, List.of(resources));
    }

    public int size() {
        return resources.size();
    }
}
