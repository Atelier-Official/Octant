package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.ConsumeResult;
import cc.wecraft.octant.api.tx.ConsumeStatus;
import cc.wecraft.octant.api.tx.Ticket;
import cc.wecraft.octant.api.tx.TicketService;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存票据池：签发、查看、原子消费、过期清理。
 *
 * <p>票据不持久化——它表达的是“这一次打开菜单到点击确认之间的短窗口”，重启后
 * 重新报价更合理。容量上限防止异常调用把内存撑爆；达到上限时先清理过期票据，
 * 仍然满则拒绝签发，让业务重新报价。</p>
 *
 * <p>消费保留短期“已消费”墓碑，用于区分 {@code CONSUMED} 与 {@code NOT_FOUND}；
 * 墓碑随过期清理一并回收。</p>
 */
public final class SimpleTicketService implements TicketService {

    private static final long TOMBSTONE_MILLIS = 3_600_000L;

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, Long> consumed = new ConcurrentHashMap<>();
    private final int capacity;

    public SimpleTicketService(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    @Override
    public Ticket issue(UUID holder, String businessKey, long ttlMillis, Map<String, String> payload) {
        Objects.requireNonNull(holder, "holder");
        if (ttlMillis <= 0) {
            throw new TxException(TxReason.ILLEGAL_STATE, "ticket ttl must be positive");
        }
        if (tickets.size() >= capacity) {
            purgeExpired();
        }
        if (tickets.size() >= capacity) {
            throw new TxException(TxReason.CAPACITY_EXCEEDED,
                    "ticket capacity " + capacity + " reached");
        }
        long now = System.currentTimeMillis();
        Ticket ticket = new Ticket(UUID.randomUUID().toString(), holder, businessKey,
                now, now + ttlMillis, payload == null ? Map.of() : payload);
        tickets.put(ticket.id(), ticket);
        return ticket;
    }

    @Override
    public Optional<Ticket> peek(String ticketId) {
        if (ticketId == null || ticketId.isBlank()) {
            return Optional.empty();
        }
        Ticket ticket = tickets.get(ticketId);
        if (ticket == null) {
            return Optional.empty();
        }
        if (ticket.expired(System.currentTimeMillis())) {
            tickets.remove(ticketId, ticket);
            return Optional.empty();
        }
        return Optional.of(ticket);
    }

    @Override
    public Optional<Ticket> consume(String ticketId, UUID holder) {
        ConsumeResult result = consumeResult(ticketId, holder);
        return result.success() ? Optional.of(result.ticket()) : Optional.empty();
    }

    @Override
    public ConsumeResult consumeResult(String ticketId, UUID holder) {
        if (ticketId == null || ticketId.isBlank()) {
            return ConsumeResult.fail(ConsumeStatus.NOT_FOUND);
        }
        Ticket ticket = tickets.get(ticketId);
        if (ticket == null) {
            return ConsumeResult.fail(consumed.containsKey(ticketId)
                    ? ConsumeStatus.CONSUMED : ConsumeStatus.NOT_FOUND);
        }
        if (ticket.expired(System.currentTimeMillis())) {
            tickets.remove(ticketId, ticket);
            return ConsumeResult.fail(ConsumeStatus.EXPIRED);
        }
        if (holder == null || !ticket.holder().equals(holder)) {
            return ConsumeResult.fail(ConsumeStatus.HOLDER_MISMATCH);
        }
        if (!tickets.remove(ticketId, ticket)) {
            return ConsumeResult.fail(ConsumeStatus.CONSUMED);
        }
        consumed.put(ticketId, System.currentTimeMillis());
        return ConsumeResult.ok(ticket);
    }

    @Override
    public int size() {
        return tickets.size();
    }

    @Override
    public int purgeExpired() {
        long now = System.currentTimeMillis();
        int removed = 0;
        for (Ticket ticket : tickets.values()) {
            if (ticket.expired(now) && tickets.remove(ticket.id(), ticket)) {
                removed++;
            }
        }
        consumed.entrySet().removeIf(entry -> now - entry.getValue() > TOMBSTONE_MILLIS);
        return removed;
    }

    @Override
    public int revoke(String businessKey) {
        if (businessKey == null || businessKey.isBlank()) {
            return 0;
        }
        int removed = 0;
        for (Ticket ticket : tickets.values()) {
            if (businessKey.equals(ticket.businessKey()) && tickets.remove(ticket.id(), ticket)) {
                removed++;
            }
        }
        return removed;
    }

    @Override
    public int revoke(UUID holder, String businessKey) {
        if (holder == null || businessKey == null || businessKey.isBlank()) {
            return 0;
        }
        int removed = 0;
        for (Ticket ticket : tickets.values()) {
            if (businessKey.equals(ticket.businessKey()) && holder.equals(ticket.holder())
                    && tickets.remove(ticket.id(), ticket)) {
                removed++;
            }
        }
        return removed;
    }
}
