package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.tx.ConsumeResult;
import cc.wecraft.octant.api.tx.ConsumeStatus;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.LedgerSnapshot;
import cc.wecraft.octant.api.tx.LedgerState;
import cc.wecraft.octant.api.tx.ResourceLine;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.SettlementReceipt;
import cc.wecraft.octant.api.tx.Ticket;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交易领域值对象单测：{@link ResourceLine} 的缩放舍入、{@link SettlementPlan}、
 * {@link SettlementReceipt}、{@link LedgerRequest}/{@link LedgerSnapshot}、
 * {@link Ticket}、{@link ConsumeResult} 与 {@link TxException}。
 */
class SettlementModelTest {

    private static final UUID HOLDER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    private static ResourceLine diamonds(int amount) {
        return ResourceLine.item(ItemRef.parse("minecraft:diamond", amount));
    }

    // ── ResourceLine ──────────────────────────────────────────────────────────

    @Test
    void resourceLineFactoriesNormaliseCurrencyAndRejectNonPositiveCoins() {
        ResourceLine item = diamonds(3);
        assertTrue(item.isItem());
        assertEquals(0.0, item.coins());
        assertEquals("", item.currency());
        assertEquals("minecraft:diamond", item.item().key());

        ResourceLine defaultCoins = ResourceLine.coins(12.5);
        assertFalse(defaultCoins.isItem());
        assertEquals("default", defaultCoins.currency());
        assertEquals(12.5, defaultCoins.coins());

        assertEquals("gems", ResourceLine.coins(3.0, " gems ").currency());
        assertEquals("default", ResourceLine.coins(3.0, null).currency());
        assertEquals("default", ResourceLine.coins(3.0, "   ").currency());

        assertThrows(IllegalArgumentException.class, () -> ResourceLine.coins(0.0));
        assertThrows(IllegalArgumentException.class, () -> ResourceLine.coins(-1.0));
        assertThrows(IllegalArgumentException.class, () -> ResourceLine.coins(Double.NaN));
        assertThrows(NullPointerException.class, () -> ResourceLine.item(null));
    }

    @Test
    void itemLineScaledUsesFloorWithEpsilon() {
        assertEquals(diamonds(5), diamonds(10).scaled(0.5));
        assertEquals(diamonds(3), diamonds(10).scaled(0.3), "10 × 0.3 的浮点误差由 +1e-9 吸收");
        assertEquals(diamonds(1), diamonds(3).scaled(0.5));
        assertEquals(diamonds(1), diamonds(5).scaled(0.2));
        assertEquals(diamonds(10), diamonds(10).scaled(1.0));
        assertNull(diamonds(1).scaled(0.99), "不足 1 件返回 null");
        assertNull(diamonds(10).scaled(0.0));
        assertNull(diamonds(3).scaled(0.33), "floor(0.99) = 0");
    }

    @Test
    void coinLineScaledRoundsDownToCentsAndKeepsCurrency() {
        ResourceLine half = ResourceLine.coins(33.33).scaled(0.5);
        assertEquals(16.66, half.coins());
        assertEquals("default", half.currency());

        assertEquals(33.3, ResourceLine.coins(100.0).scaled(0.333).coins());
        assertEquals(25.55, ResourceLine.coins(25.55).scaled(1.0).coins(),
                "25.55 × 100 的浮点误差由 +1e-9 吸收");
        assertEquals(10.0, ResourceLine.coins(10.0).scaled(1.0).coins());
        assertNull(ResourceLine.coins(0.01).scaled(0.5), "不足 1 分返回 null");
        assertNull(ResourceLine.coins(10.0).scaled(0.0));

        ResourceLine gems = ResourceLine.coins(10.0, "gems").scaled(0.25);
        assertEquals("gems", gems.currency());
        assertEquals(2.5, gems.coins());
    }

    @Test
    void scaledRejectsRatioOutsideUnitInterval() {
        assertThrows(IllegalArgumentException.class, () -> diamonds(1).scaled(-0.01));
        assertThrows(IllegalArgumentException.class, () -> diamonds(1).scaled(1.01));
        assertThrows(IllegalArgumentException.class, () -> ResourceLine.coins(1.0).scaled(Double.NaN));
    }

    // ── SettlementPlan ────────────────────────────────────────────────────────

    @Test
    void planFactoriesProduceExpectedRatios() {
        LedgerRequest request = LedgerRequest.of(HOLDER, "plan", diamonds(1), ResourceLine.coins(5));

        SettlementPlan all = SettlementPlan.keepAll(request);
        assertEquals(2, all.size());
        assertEquals(1.0, all.keepRatio(0));
        assertEquals(1.0, all.keepRatio(1));

        SettlementPlan none = SettlementPlan.releaseAll(request);
        assertEquals(0.0, none.keepRatio(0));
        assertEquals(0.0, none.keepRatio(1));

        SettlementPlan mixed = new SettlementPlan(List.of(0.25, 0.75));
        assertEquals(0.25, mixed.keepRatio(0));
        assertEquals(0.75, mixed.keepRatio(1));

        assertEquals(0.4, SettlementPlan.ratio(request, 0.4).keepRatio(1));

        assertThrows(IllegalArgumentException.class, () -> new SettlementPlan(List.of(1.1)));
        assertThrows(IllegalArgumentException.class, () -> new SettlementPlan(List.of(-0.1)));
        assertThrows(NullPointerException.class, () -> new SettlementPlan(null));
        assertThrows(IndexOutOfBoundsException.class, () -> all.keepRatio(2));
        assertThrows(UnsupportedOperationException.class, () -> all.keepRatios().add(0.5));
    }

    // ── SettlementReceipt ─────────────────────────────────────────────────────

    @Test
    void receiptSplitsLinesIntoKeptAndReleasedAndAggregatesRefunds() {
        LedgerRequest request = LedgerRequest.of(HOLDER, "receipt",
                diamonds(5), ResourceLine.coins(40.0), ResourceLine.coins(10.0, "gems"));
        SettlementPlan plan = new SettlementPlan(List.of(0.4, 0.75, 0.5));

        SettlementReceipt receipt = SettlementReceipt.of(request, plan, "hash-1");

        assertEquals(List.of(diamonds(2), ResourceLine.coins(30.0), ResourceLine.coins(5.0, "gems")),
                receipt.keptLines());
        assertEquals(List.of(diamonds(3), ResourceLine.coins(10.0), ResourceLine.coins(5.0, "gems")),
                receipt.releasedLines());
        assertEquals(Map.of("default", 10.0, "gems", 5.0), receipt.refundedCoins());
        assertEquals("hash-1", receipt.planHash());
        assertTrue(receipt.settledAt() > 0);
    }

    @Test
    void receiptMergesRefundsOfSameCurrencyAndHandlesExtremes() {
        LedgerRequest request = LedgerRequest.of(HOLDER, "merge",
                ResourceLine.coins(10.0), ResourceLine.coins(5.0), diamonds(2));

        SettlementReceipt releaseAll = SettlementReceipt.of(request, SettlementPlan.releaseAll(request), "h");
        assertTrue(releaseAll.keptLines().isEmpty());
        assertEquals(List.of(ResourceLine.coins(10.0), ResourceLine.coins(5.0), diamonds(2)),
                releaseAll.releasedLines());
        assertEquals(Map.of("default", 15.0), releaseAll.refundedCoins());

        SettlementReceipt keepAll = SettlementReceipt.of(request, SettlementPlan.keepAll(request), "h");
        assertEquals(3, keepAll.keptLines().size());
        assertTrue(keepAll.releasedLines().isEmpty());
        assertTrue(keepAll.refundedCoins().isEmpty());

        SettlementReceipt rollback = SettlementReceipt.rollbackOf(request);
        assertEquals("rollback", rollback.planHash());
        assertTrue(rollback.keptLines().isEmpty());
        assertEquals(3, rollback.releasedLines().size());
        assertEquals(Map.of("default", 15.0), rollback.refundedCoins());

        // 不足 1 件/1 分的行不进入任何列表
        LedgerRequest tiny = LedgerRequest.of(HOLDER, "tiny", diamonds(1), ResourceLine.coins(0.01));
        SettlementReceipt half = SettlementReceipt.of(tiny, SettlementPlan.ratio(tiny, 0.5), "h");
        assertTrue(half.keptLines().isEmpty());
        assertTrue(half.releasedLines().isEmpty());
        assertTrue(half.refundedCoins().isEmpty());

        SettlementReceipt manual = new SettlementReceipt(List.of(), List.of(), Map.of(), 1L, null);
        assertEquals("", manual.planHash());
        assertThrows(NullPointerException.class,
                () -> new SettlementReceipt(List.of(), List.of(), null, 1L, "h"));
    }

    // ── LedgerRequest / LedgerSnapshot ────────────────────────────────────────

    @Test
    void ledgerRequestNormalisesFieldsAndRequiresResources() {
        LedgerRequest request = new LedgerRequest(HOLDER, "  order-7  ", List.of(diamonds(1), ResourceLine.coins(2.0)));
        assertEquals("order-7", request.businessKey());
        assertEquals(2, request.size());
        assertThrows(UnsupportedOperationException.class, () -> request.resources().add(diamonds(1)));

        assertEquals("", new LedgerRequest(HOLDER, null, List.of(diamonds(1))).businessKey());
        assertThrows(IllegalArgumentException.class, () -> new LedgerRequest(HOLDER, "k", List.of()));
        assertThrows(NullPointerException.class, () -> new LedgerRequest(null, "k", List.of(diamonds(1))));
        assertThrows(NullPointerException.class, () -> new LedgerRequest(HOLDER, "k", null));
    }

    @Test
    void ledgerSnapshotRebuildsRequestAndKnowsTerminalStates() {
        LedgerRequest request = LedgerRequest.of(HOLDER, "snap", diamonds(2), ResourceLine.coins(3.0));
        SettlementPlan plan = SettlementPlan.ratio(request, 0.5);

        LedgerSnapshot open = new LedgerSnapshot(UUID.randomUUID(), HOLDER, " snap ", LedgerState.OPEN,
                request.resources(), null, 100L, 100L);
        assertFalse(open.terminal());
        assertEquals("snap", open.businessKey());
        assertEquals(request, open.request());
        assertNull(open.plan());
        assertThrows(NullPointerException.class, () -> new LedgerSnapshot(null, HOLDER, "k", LedgerState.OPEN,
                request.resources(), null, 1L, 1L));

        LedgerSnapshot settled = new LedgerSnapshot(open.handleId(), HOLDER, "snap", LedgerState.SETTLED,
                request.resources(), plan, 100L, 200L);
        assertFalse(settled.terminal());
        assertEquals(plan, settled.plan());

        assertTrue(new LedgerSnapshot(open.handleId(), HOLDER, "snap", LedgerState.COMMITTED,
                request.resources(), plan, 100L, 300L).terminal());
        assertTrue(new LedgerSnapshot(open.handleId(), HOLDER, "snap", LedgerState.ROLLED_BACK,
                request.resources(), null, 100L, 300L).terminal());

        assertFalse(LedgerState.OPEN.terminal());
        assertFalse(LedgerState.SETTLED.terminal());
        assertTrue(LedgerState.COMMITTED.terminal());
        assertTrue(LedgerState.ROLLED_BACK.terminal());
    }

    // ── Ticket / ConsumeResult / TxException ─────────────────────────────────

    @Test
    void ticketValidatesFieldsAndTracksExpiry() {
        Ticket ticket = new Ticket("  t-1  ", HOLDER, "  biz  ", 1_000L, 2_000L, Map.of("k", "v"));
        assertEquals("t-1", ticket.id());
        assertEquals("biz", ticket.businessKey());
        assertEquals(1_000L, ticket.issuedAt());
        assertEquals(2_000L, ticket.expiresAt());
        assertEquals("v", ticket.payload().get("k"));
        assertFalse(ticket.expired(1_999L));
        assertTrue(ticket.expired(2_000L), "到期时刻本身即视为过期");
        assertTrue(ticket.expired(2_001L));
        assertEquals(1L, ticket.remainingMillis(1_999L));
        assertEquals(0L, ticket.remainingMillis(2_000L));
        assertEquals(0L, ticket.remainingMillis(9_999L));

        Ticket defaults = new Ticket("t-2", HOLDER, null, 1L, 2L, Map.of());
        assertEquals("", defaults.businessKey());
        assertTrue(defaults.payload().isEmpty());

        assertThrows(IllegalArgumentException.class, () -> new Ticket("  ", HOLDER, "k", 1L, 2L, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new Ticket(null, HOLDER, "k", 1L, 2L, Map.of()));
        assertThrows(NullPointerException.class, () -> new Ticket("t", null, "k", 1L, 2L, Map.of()));
        assertThrows(NullPointerException.class, () -> new Ticket("t", HOLDER, "k", 1L, 2L, null));
        assertThrows(UnsupportedOperationException.class, () -> ticket.payload().put("x", "y"));
    }

    @Test
    void consumeResultFactoriesEnforceInvariants() {
        Ticket ticket = new Ticket("t-1", HOLDER, "biz", 1L, 100L, Map.of());

        ConsumeResult ok = ConsumeResult.ok(ticket);
        assertTrue(ok.success());
        assertEquals(ConsumeStatus.OK, ok.status());
        assertEquals(ticket, ok.ticket());

        ConsumeResult expired = ConsumeResult.fail(ConsumeStatus.EXPIRED);
        assertFalse(expired.success());
        assertNull(expired.ticket());
        for (ConsumeStatus status : List.of(ConsumeStatus.NOT_FOUND, ConsumeStatus.EXPIRED,
                ConsumeStatus.CONSUMED, ConsumeStatus.HOLDER_MISMATCH)) {
            assertFalse(ConsumeResult.fail(status).success(), status.name());
        }

        assertThrows(IllegalArgumentException.class, () -> ConsumeResult.fail(ConsumeStatus.OK));
        assertThrows(NullPointerException.class, () -> ConsumeResult.ok(null));
        assertThrows(NullPointerException.class, () -> new ConsumeResult(null, null));
    }

    @Test
    void txExceptionCarriesReasonAndOptionalDetails() {
        TxException simple = new TxException(TxReason.DUPLICATE, "dup");
        assertEquals(TxReason.DUPLICATE, simple.reason());
        assertEquals("dup", simple.getMessage());
        assertEquals("", simple.resourceKey());
        assertEquals(0.0, simple.required());
        assertEquals(0.0, simple.available());
        assertNull(simple.getCause());

        IllegalStateException cause = new IllegalStateException("root");
        TxException withCause = new TxException(TxReason.RELEASE_FAILED, "release", cause);
        assertEquals(TxReason.RELEASE_FAILED, withCause.reason());
        assertEquals(cause, withCause.getCause());

        TxException detailed = new TxException(TxReason.INSUFFICIENT_FUNDS, "short", "coin:default", 10.0, 4.0);
        assertEquals("coin:default", detailed.resourceKey());
        assertEquals(10.0, detailed.required());
        assertEquals(4.0, detailed.available());
        assertEquals("", new TxException(TxReason.OFFLINE, "m", (String) null, 0, 0).resourceKey());
    }
}
