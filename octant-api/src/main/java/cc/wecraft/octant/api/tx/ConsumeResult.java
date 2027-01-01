package cc.wecraft.octant.api.tx;

import java.util.Objects;

/**
 * 票据消费结果：成功时携带票据，失败时 {@code ticket} 为空。
 */
public record ConsumeResult(ConsumeStatus status, Ticket ticket) {

    public ConsumeResult {
        status = Objects.requireNonNull(status, "status");
    }

    public static ConsumeResult ok(Ticket ticket) {
        return new ConsumeResult(ConsumeStatus.OK, Objects.requireNonNull(ticket, "ticket"));
    }

    public static ConsumeResult fail(ConsumeStatus status) {
        if (status == ConsumeStatus.OK) {
            throw new IllegalArgumentException("OK result requires a ticket");
        }
        return new ConsumeResult(status, null);
    }

    public boolean success() {
        return status == ConsumeStatus.OK;
    }
}
