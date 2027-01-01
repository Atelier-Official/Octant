package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.ConsumeResult;
import cc.wecraft.octant.api.tx.ConsumeStatus;
import cc.wecraft.octant.api.tx.Ticket;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SimpleTicketService} 单测：签发、原子消费、持有者校验、过期清理、
 * 容量上限与按业务键撤销。
 */
class SimpleTicketServiceTest {

    private static final UUID HOLDER = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private static void awaitUntil(long epochMillis) {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < epochMillis && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(System.currentTimeMillis() >= epochMillis, "等待票据过期超时");
    }

    // ── 签发 ──────────────────────────────────────────────────────────────────

    @Test
    void issueValidatesArgumentsAndReturnsPopulatedTicket() {
        SimpleTicketService service = new SimpleTicketService(8);

        Ticket ticket = service.issue(HOLDER, "  buy-1  ", 60_000L, Map.of("item", "sword"));

        assertNotNull(ticket.id());
        assertFalse(ticket.id().isBlank());
        assertEquals(HOLDER, ticket.holder());
        assertEquals("buy-1", ticket.businessKey());
        assertEquals("sword", ticket.payload().get("item"));
        assertTrue(ticket.issuedAt() > 0);
        assertEquals(ticket.issuedAt() + 60_000L, ticket.expiresAt());
        assertEquals(1, service.size());

        Ticket second = service.issue(HOLDER, "buy-2", 60_000L);
        assertNotEquals(ticket.id(), second.id());
        assertTrue(second.payload().isEmpty(), "缺省 payload 为空表");
        assertTrue(service.issue(HOLDER, "buy-3", 60_000L, null).payload().isEmpty());

        TxException zeroTtl = assertThrows(TxException.class,
                () -> service.issue(HOLDER, "k", 0L, Map.of()));
        assertEquals(TxReason.ILLEGAL_STATE, zeroTtl.reason());
        assertThrows(TxException.class, () -> service.issue(HOLDER, "k", -5L, Map.of()));
        assertThrows(NullPointerException.class, () -> service.issue(null, "k", 1000L, Map.of()));
        assertEquals(3, service.size());
    }

    // ── 查看与消费 ────────────────────────────────────────────────────────────

    @Test
    void peekReturnsActiveTicketAndIgnoresBlankOrUnknownIds() {
        SimpleTicketService service = new SimpleTicketService(8);
        Ticket ticket = service.issue(HOLDER, "peek", 60_000L, Map.of("a", "b"));

        assertEquals(Optional.of(ticket), service.peek(ticket.id()));
        assertEquals(Optional.empty(), service.peek(null));
        assertEquals(Optional.empty(), service.peek("  "));
        assertEquals(Optional.empty(), service.peek("no-such-ticket"));
        assertEquals(1, service.size(), "peek 不改变票据池");
    }

    @Test
    void consumeChecksHolderThenAtomicallyRemovesTicket() {
        SimpleTicketService service = new SimpleTicketService(8);
        Ticket ticket = service.issue(HOLDER, "buy-1", 60_000L, Map.of("item", "sword"));

        ConsumeResult mismatch = service.consumeResult(ticket.id(), OTHER);
        assertEquals(ConsumeStatus.HOLDER_MISMATCH, mismatch.status());
        assertFalse(mismatch.success());
        assertNull(mismatch.ticket());
        assertEquals(1, service.size(), "持有者不符时票据仍在池中");

        assertEquals(ConsumeStatus.HOLDER_MISMATCH, service.consumeResult(ticket.id(), null).status());

        ConsumeResult ok = service.consumeResult(ticket.id(), HOLDER);
        assertTrue(ok.success());
        assertEquals(ConsumeStatus.OK, ok.status());
        assertEquals(ticket, ok.ticket());
        assertEquals(0, service.size());

        ConsumeResult again = service.consumeResult(ticket.id(), HOLDER);
        assertEquals(ConsumeStatus.CONSUMED, again.status(), "已消费的票据留下墓碑，与未知 id 区分");
        assertNull(again.ticket());
        assertEquals(Optional.empty(), service.consume(ticket.id(), HOLDER));

        assertEquals(ConsumeStatus.NOT_FOUND, service.consumeResult("never-issued", HOLDER).status());
        assertEquals(ConsumeStatus.NOT_FOUND, service.consumeResult(null, HOLDER).status());
        assertEquals(ConsumeStatus.NOT_FOUND, service.consumeResult("   ", HOLDER).status());
        assertEquals(Optional.empty(), service.consume("never-issued", HOLDER));

        Ticket second = service.issue(HOLDER, "buy-2", 60_000L);
        assertEquals(Optional.of(second), service.consume(second.id(), HOLDER), "consume() 成功时返回票据");
        assertEquals(0, service.size());
    }

    @Test
    void expiredTicketsAreRemovedOnPeekAndConsume() {
        SimpleTicketService service = new SimpleTicketService(8);

        Ticket peeked = service.issue(HOLDER, "peek-expired", 5L);
        awaitUntil(peeked.expiresAt());
        assertEquals(Optional.empty(), service.peek(peeked.id()));
        assertEquals(0, service.size(), "peek 遇到过期票据顺手删除");

        Ticket consumed = service.issue(HOLDER, "consume-expired", 5L);
        awaitUntil(consumed.expiresAt());
        ConsumeResult result = service.consumeResult(consumed.id(), HOLDER);
        assertEquals(ConsumeStatus.EXPIRED, result.status());
        assertNull(result.ticket());
        assertEquals(Optional.empty(), service.consume(consumed.id(), HOLDER));

        // 过期票据被移除后没有墓碑：再次查询按 NOT_FOUND 处理
        assertEquals(ConsumeStatus.NOT_FOUND, service.consumeResult(consumed.id(), HOLDER).status());
        assertEquals(0, service.size());
    }

    // ── 容量与清理 ────────────────────────────────────────────────────────────

    @Test
    void capacityRejectsIssueButExpiredTicketsArePurgedFirst() {
        SimpleTicketService service = new SimpleTicketService(2);
        service.issue(HOLDER, "first", 60_000L);
        service.issue(HOLDER, "second", 60_000L);
        assertEquals(2, service.size());

        TxException full = assertThrows(TxException.class,
                () -> service.issue(HOLDER, "third", 60_000L));
        assertEquals(TxReason.CAPACITY_EXCEEDED, full.reason());
        assertEquals(2, service.size());
        assertEquals(0, service.purgeExpired(), "都未过期时清理不腾出位置");

        // 容量已满但其中有票据过期：签发前先 purgeExpired 腾出位置
        SimpleTicketService purgeable = new SimpleTicketService(2);
        Ticket shortLived = purgeable.issue(HOLDER, "short", 5L);
        purgeable.issue(HOLDER, "long", 60_000L);
        awaitUntil(shortLived.expiresAt());
        Ticket third = purgeable.issue(HOLDER, "third", 60_000L);
        assertEquals("third", third.businessKey());
        assertEquals(2, purgeable.size(), "过期票据被清理后腾出位置");

        // 容量参数最小为 1
        SimpleTicketService single = new SimpleTicketService(0);
        single.issue(HOLDER, "only", 60_000L);
        assertEquals(TxReason.CAPACITY_EXCEEDED,
                assertThrows(TxException.class, () -> single.issue(HOLDER, "extra", 60_000L)).reason());
    }

    @Test
    void purgeExpiredRemovesOnlyExpiredTickets() {
        SimpleTicketService service = new SimpleTicketService(8);
        Ticket shortLived = service.issue(HOLDER, "short", 5L);
        service.issue(OTHER, "long", 60_000L);
        awaitUntil(shortLived.expiresAt());

        assertEquals(1, service.purgeExpired());
        assertEquals(1, service.size());
        assertEquals(0, service.purgeExpired());
    }

    // ── 撤销 ──────────────────────────────────────────────────────────────────

    @Test
    void revokeByBusinessKeyRemovesAllMatchingTickets() {
        SimpleTicketService service = new SimpleTicketService(8);
        service.issue(HOLDER, "promo", 60_000L);
        service.issue(OTHER, "promo", 60_000L);
        Ticket keep = service.issue(HOLDER, "other", 60_000L);

        assertEquals(2, service.revoke("promo"));
        assertEquals(1, service.size());
        assertEquals(Optional.of(keep), service.peek(keep.id()));
        assertEquals(0, service.revoke("promo"));
        assertEquals(0, service.revoke((String) null));
        assertEquals(0, service.revoke("   "));

        Ticket revokedAgain = service.issue(HOLDER, "gone", 60_000L);
        assertEquals(1, service.revoke("gone"));
        assertEquals(ConsumeStatus.NOT_FOUND, service.consumeResult(revokedAgain.id(), HOLDER).status(),
                "被撤销的票据不留下已消费墓碑");
    }

    @Test
    void revokeByHolderAndBusinessKeyOnlyTouchesThatHolder() {
        SimpleTicketService service = new SimpleTicketService(8);
        Ticket mine = service.issue(HOLDER, "promo", 60_000L);
        Ticket theirs = service.issue(OTHER, "promo", 60_000L);

        assertEquals(1, service.revoke(HOLDER, "promo"));
        assertEquals(0, service.revoke(HOLDER, "promo"));
        assertEquals(Optional.of(theirs), service.peek(theirs.id()));
        assertEquals(1, service.size());

        assertEquals(0, service.revoke(null, "promo"));
        assertEquals(0, service.revoke(HOLDER, null));
        assertEquals(0, service.revoke(HOLDER, "  "));
        assertEquals(1, service.revoke(OTHER, "promo"));
        assertEquals(0, service.size());
        assertFalse(service.peek(mine.id()).isPresent());
    }
}
