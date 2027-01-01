package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.tx.LedgerHandle;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.LedgerSnapshot;
import cc.wecraft.octant.api.tx.LedgerState;
import cc.wecraft.octant.api.tx.ResourceLine;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.SettlementReceipt;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MemoryLedger} 与 {@link AbstractLedger} 状态机的纯 JVM 单测：
 * 冻结原子性、业务键幂等、结算/提交/回滚、部分退款、断点续跑与快照查询。
 */
class MemoryLedgerTest {

    private static final UUID HOLDER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String DIAMOND = "item:minecraft:diamond";
    private static final String COIN = "coin:default";
    private static final String GEMS = "coin:gems";

    private MemoryLedger ledger;

    @BeforeEach
    void setUp() {
        ledger = new MemoryLedger();
    }

    private static ResourceLine diamonds(int amount) {
        return ResourceLine.item(ItemRef.parse("minecraft:diamond", amount));
    }

    private void seedAll() {
        ledger.seed(HOLDER, DIAMOND, 10)
                .seed(HOLDER, COIN, 100)
                .seed(HOLDER, GEMS, 50);
    }

    private static void awaitNextMillis(long previous) {
        long deadline = System.currentTimeMillis() + 2_000;
        while (System.currentTimeMillis() <= previous && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
    }

    // ── 冻结 ──────────────────────────────────────────────────────────────────

    @Test
    void beginFreezesEveryLineAtomically() {
        seedAll();
        LedgerRequest request = LedgerRequest.of(HOLDER, "buy:1",
                diamonds(3), ResourceLine.coins(40), ResourceLine.coins(10, "gems"));

        LedgerHandle handle = ledger.begin(request);

        assertNotNull(handle.id());
        assertEquals(LedgerState.OPEN, handle.state());
        assertEquals(request, handle.request());
        assertEquals(1, ledger.openCount());
        assertEquals(7.0, ledger.balance(HOLDER, DIAMOND));
        assertEquals(60.0, ledger.balance(HOLDER, COIN));
        assertEquals(40.0, ledger.balance(HOLDER, GEMS));
        assertEquals(0.0, ledger.balance(OTHER, DIAMOND), "其他持有者余额不受影响");
    }

    @Test
    void insufficientFundsLeavesAllBalancesUntouched() {
        ledger.seed(HOLDER, DIAMOND, 10).seed(HOLDER, COIN, 50);

        TxException error = assertThrows(TxException.class, () -> ledger.begin(
                LedgerRequest.of(HOLDER, "buy:1", diamonds(3), ResourceLine.coins(100))));

        assertEquals(TxReason.INSUFFICIENT_FUNDS, error.reason());
        assertTrue(error.getMessage().contains("not enough coin:default"), error.getMessage());
        assertEquals(10.0, ledger.balance(HOLDER, DIAMOND), "第 1 行通过校验也不得先扣");
        assertEquals(50.0, ledger.balance(HOLDER, COIN));
        assertEquals(0, ledger.openCount());
    }

    @Test
    void missingItemReportsMissingItemReason() {
        TxException error = assertThrows(TxException.class,
                () -> ledger.begin(LedgerRequest.of(HOLDER, "buy:1", diamonds(1))));
        assertEquals(TxReason.MISSING_ITEM, error.reason());
        assertTrue(error.getMessage().contains(DIAMOND), error.getMessage());
        assertEquals(0, ledger.openCount());
    }

    @Test
    void seedRejectsNegativeAmountsAndBalanceIsCaseInsensitive() {
        assertThrows(IllegalArgumentException.class, () -> ledger.seed(HOLDER, "coin:gems", -1.0));
        assertEquals(0.0, ledger.balance(HOLDER, "coin:never-seeded"));

        ledger.seed(HOLDER, "COIN:GEMS", 5.0);
        assertEquals(5.0, ledger.balance(HOLDER, "coin:gems"));
    }

    @Test
    void duplicateBusinessKeyIsRejectedOnlyWhileNonTerminal() {
        ledger.seed(HOLDER, DIAMOND, 10).seed(HOLDER, COIN, 100).seed(OTHER, COIN, 100);

        LedgerHandle first = ledger.begin(LedgerRequest.of(HOLDER, "order-1", diamonds(1)));
        TxException duplicate = assertThrows(TxException.class,
                () -> ledger.begin(LedgerRequest.of(HOLDER, "order-1", ResourceLine.coins(10))));
        assertEquals(TxReason.DUPLICATE, duplicate.reason());
        assertTrue(duplicate.getMessage().contains("order-1"), duplicate.getMessage());
        assertTrue(duplicate.getMessage().contains(first.id().toString()), duplicate.getMessage());
        assertEquals(9.0, ledger.balance(HOLDER, DIAMOND));
        assertEquals(100.0, ledger.balance(HOLDER, COIN), "重复请求不得扣款");

        LedgerHandle otherHolder = ledger.begin(LedgerRequest.of(OTHER, "order-1", ResourceLine.coins(10)));
        assertEquals(LedgerState.OPEN, otherHolder.state(), "业务键只在同一持有者内去重");

        // 空业务键不做去重
        ledger.begin(LedgerRequest.of(HOLDER, "", ResourceLine.coins(5)));
        ledger.begin(LedgerRequest.of(HOLDER, "   ", ResourceLine.coins(5)));
        assertEquals(90.0, ledger.balance(HOLDER, COIN));

        // 原句柄提交后同业务键可以重新开单
        first.commit();
        LedgerHandle again = ledger.begin(LedgerRequest.of(HOLDER, "order-1", diamonds(1)));
        assertEquals(LedgerState.OPEN, again.state());
        assertEquals(8.0, ledger.balance(HOLDER, DIAMOND));
    }

    // ── 提交与结算 ────────────────────────────────────────────────────────────

    @Test
    void commitWithoutSettleKeepsEverythingAndIsIdempotent() {
        seedAll();
        LedgerHandle handle = ledger.begin(LedgerRequest.of(HOLDER, "keep-all",
                diamonds(2), ResourceLine.coins(30)));

        SettlementReceipt receipt = handle.commit();

        assertEquals(LedgerState.COMMITTED, handle.state());
        assertEquals(0, ledger.openCount());
        assertEquals(8.0, ledger.balance(HOLDER, DIAMOND), "全部保留时提交不再退款");
        assertEquals(70.0, ledger.balance(HOLDER, COIN));
        assertEquals(2, receipt.keptLines().size());
        assertEquals(diamonds(2), receipt.keptLines().get(0));
        assertEquals(ResourceLine.coins(30), receipt.keptLines().get(1));
        assertTrue(receipt.releasedLines().isEmpty());
        assertTrue(receipt.refundedCoins().isEmpty());
        assertTrue(receipt.planHash().endsWith("-2"), receipt.planHash());
        assertFalse(receipt.planHash().equals("rollback"));
        assertTrue(receipt.settledAt() > 0);

        assertSame(receipt, handle.commit(), "重复提交返回同一回执");
        assertEquals(8.0, ledger.balance(HOLDER, DIAMOND), "重复提交不得重复退款");
        assertEquals(70.0, ledger.balance(HOLDER, COIN));

        assertThrows(TxException.class, handle::rollback);
        assertThrows(TxException.class, () -> handle.settle(SettlementPlan.keepAll(handle.request())));
    }

    @Test
    void settleThenCommitRefundsUnkeptFraction() {
        seedAll();
        LedgerRequest request = LedgerRequest.of(HOLDER, "partial",
                diamonds(5), ResourceLine.coins(40), ResourceLine.coins(10, "gems"));
        LedgerHandle handle = ledger.begin(request);
        // 冻结后：钻石 5、default 60、gems 40
        SettlementPlan plan = SettlementPlan.ratio(request, 0.5);

        SettlementReceipt settled = handle.settle(plan);

        assertEquals(LedgerState.SETTLED, handle.state());
        assertEquals(5.0, ledger.balance(HOLDER, DIAMOND), "settle 本身不动余额，释放发生在 commit");
        assertEquals(60.0, ledger.balance(HOLDER, COIN));
        assertEquals(40.0, ledger.balance(HOLDER, GEMS));
        assertEquals(1, ledger.openCount(), "SETTLED 仍是非终结状态");

        // 保留 50%：钻石 5 → 保留 2、退 2（向下取整）；金币 40 → 各 20；宝石币 10 → 各 5
        assertEquals(List.of(diamonds(2), ResourceLine.coins(20.0), ResourceLine.coins(5.0, "gems")),
                settled.keptLines());
        assertEquals(settled.keptLines(), settled.releasedLines());
        assertEquals(Map.of("default", 20.0, "gems", 5.0), settled.refundedCoins());
        assertTrue(settled.planHash().endsWith("-3"), settled.planHash());

        SettlementReceipt committed = handle.commit();
        assertEquals(LedgerState.COMMITTED, handle.state());
        assertEquals(0, ledger.openCount());
        assertEquals(7.0, ledger.balance(HOLDER, DIAMOND), "5 + 退还 2");
        assertEquals(80.0, ledger.balance(HOLDER, COIN), "60 + 退还 20");
        assertEquals(45.0, ledger.balance(HOLDER, GEMS), "40 + 退还 5");
        assertEquals(settled.planHash(), committed.planHash());
        assertEquals(settled.refundedCoins(), committed.refundedCoins());
        assertEquals(settled.keptLines(), committed.keptLines());
    }

    @Test
    void releaseAllCommitRefundsEverythingExactly() {
        ledger.seed(HOLDER, DIAMOND, 10).seed(HOLDER, COIN, 100);
        LedgerRequest request = LedgerRequest.of(HOLDER, "refund-all",
                diamonds(4), ResourceLine.coins(25.55));

        SettlementReceipt receipt = ledger.begin(request).settle(SettlementPlan.releaseAll(request));

        assertTrue(receipt.keptLines().isEmpty());
        assertEquals(List.of(diamonds(4), ResourceLine.coins(25.55)), receipt.releasedLines());
        assertEquals(Map.of("default", 25.55), receipt.refundedCoins());
    }

    @Test
    void settleRejectsMismatchedPlanSizeAndWrongState() {
        seedAll();
        LedgerRequest request = LedgerRequest.of(HOLDER, "sizes", diamonds(1), ResourceLine.coins(5));
        LedgerHandle handle = ledger.begin(request);

        assertThrows(NullPointerException.class, () -> handle.settle(null));
        TxException mismatch = assertThrows(TxException.class,
                () -> handle.settle(SettlementPlan.releaseAll(LedgerRequest.of(HOLDER, "x", diamonds(1)))));
        assertEquals(TxReason.ILLEGAL_STATE, mismatch.reason());
        assertTrue(mismatch.getMessage().contains("1 line"), mismatch.getMessage());
        assertEquals(LedgerState.OPEN, handle.state(), "计划尺寸不符时状态不变");

        handle.settle(SettlementPlan.keepAll(request));
        assertEquals(LedgerState.SETTLED, handle.state());
    }

    // ── 回滚 ──────────────────────────────────────────────────────────────────

    @Test
    void rollbackRestoresEverythingAndIsIdempotent() {
        seedAll();
        LedgerHandle handle = ledger.begin(LedgerRequest.of(HOLDER, "cancel",
                diamonds(3), ResourceLine.coins(40)));
        assertEquals(7.0, ledger.balance(HOLDER, DIAMOND));

        SettlementReceipt receipt = handle.rollback();

        assertEquals(LedgerState.ROLLED_BACK, handle.state());
        assertEquals(0, ledger.openCount());
        assertEquals(10.0, ledger.balance(HOLDER, DIAMOND));
        assertEquals(100.0, ledger.balance(HOLDER, COIN));
        assertTrue(receipt.keptLines().isEmpty());
        assertEquals(2, receipt.releasedLines().size());
        assertEquals(Map.of("default", 40.0), receipt.refundedCoins());
        assertEquals("rollback", receipt.planHash());

        assertSame(receipt, handle.rollback(), "重复回滚返回同一回执");
        assertEquals(10.0, ledger.balance(HOLDER, DIAMOND), "重复回滚不得重复退款");
        assertThrows(TxException.class, handle::commit);
        assertThrows(TxException.class, () -> handle.settle(SettlementPlan.keepAll(handle.request())));
    }

    @Test
    void rollbackAfterSettleRestoresFullAmount() {
        seedAll();
        LedgerRequest request = LedgerRequest.of(HOLDER, "settled-then-cancel",
                diamonds(3), ResourceLine.coins(40));
        LedgerHandle handle = ledger.begin(request);
        handle.settle(SettlementPlan.ratio(request, 0.2));

        handle.rollback();

        assertEquals(LedgerState.ROLLED_BACK, handle.state());
        assertEquals(10.0, ledger.balance(HOLDER, DIAMOND));
        assertEquals(100.0, ledger.balance(HOLDER, COIN));
        assertThrows(TxException.class, handle::commit);
    }

    // ── 断点续跑 ──────────────────────────────────────────────────────────────

    @Test
    void failedReleaseResumesWithoutDoubleRefund() {
        seedAll();
        LedgerRequest request = LedgerRequest.of(HOLDER, "probe",
                diamonds(4), ResourceLine.coins(20), ResourceLine.coins(10, "gems"));
        LedgerHandle handle = ledger.begin(request);
        handle.settle(SettlementPlan.ratio(request, 0.5));
        // 冻结后：钻石 6、default 80、gems 40；各退一半 → 计划退钻石 2、default 10、gems 5
        ledger.failReleaseOnceAt(1);

        TxException failure = assertThrows(TxException.class, handle::commit);
        assertEquals(TxReason.RELEASE_FAILED, failure.reason());
        assertTrue(failure.getMessage().contains("line 1"), failure.getMessage());
        assertEquals(LedgerState.SETTLED, handle.state(), "释放失败时不得进入终态");
        assertEquals(1, ledger.openCount());
        assertEquals(8.0, ledger.balance(HOLDER, DIAMOND), "第 0 行已退 2 颗");
        assertEquals(80.0, ledger.balance(HOLDER, COIN), "第 1 行失败尚未退");
        assertEquals(40.0, ledger.balance(HOLDER, GEMS), "第 2 行尚未处理");

        SettlementReceipt receipt = handle.commit();
        assertEquals(LedgerState.COMMITTED, handle.state());
        assertEquals(0, ledger.openCount());
        assertEquals(8.0, ledger.balance(HOLDER, DIAMOND), "第 0 行续跑时跳过，不重复退");
        assertEquals(90.0, ledger.balance(HOLDER, COIN), "80 + 10");
        assertEquals(45.0, ledger.balance(HOLDER, GEMS), "40 + 5");
        assertEquals(Map.of("default", 10.0, "gems", 5.0), receipt.refundedCoins());
    }

    // ── 快照查询与恢复 ────────────────────────────────────────────────────────

    @Test
    void findAndBusinessKeyQueriesExposeActiveSnapshots() {
        seedAll();
        ledger.seed(OTHER, COIN, 10);
        LedgerHandle first = ledger.begin(LedgerRequest.of(HOLDER, "a", diamonds(1)));
        long firstCreatedAt = ledger.find(first.id()).orElseThrow().createdAt();
        awaitNextMillis(firstCreatedAt);
        LedgerHandle second = ledger.begin(LedgerRequest.of(HOLDER, "b", ResourceLine.coins(10)));
        LedgerHandle foreign = ledger.begin(LedgerRequest.of(OTHER, "a", ResourceLine.coins(1)));

        LedgerSnapshot snapshot = ledger.find(first.id()).orElseThrow();
        assertEquals(first.id(), snapshot.handleId());
        assertEquals(HOLDER, snapshot.holder());
        assertEquals("a", snapshot.businessKey());
        assertEquals(LedgerState.OPEN, snapshot.state());
        assertEquals(first.request().resources(), snapshot.resources());
        assertEquals(first.request(), snapshot.request());
        assertTrue(snapshot.createdAt() > 0);
        assertTrue(snapshot.updatedAt() >= snapshot.createdAt());
        assertNull(snapshot.plan());

        assertEquals(Optional.empty(), ledger.find(null));
        assertEquals(Optional.empty(), ledger.find(UUID.randomUUID()));
        assertEquals(Optional.empty(), ledger.findByBusinessKey(HOLDER, ""));
        assertEquals(Optional.empty(), ledger.findByBusinessKey(HOLDER, "  "));
        assertEquals(Optional.empty(), ledger.findByBusinessKey(HOLDER, null));
        assertEquals(Optional.empty(), ledger.findByBusinessKey(null, "a"));
        assertEquals(Optional.empty(), ledger.findByBusinessKey(HOLDER, "missing"));
        assertEquals(first.id(), ledger.findByBusinessKey(HOLDER, "a").orElseThrow().handleId());
        assertEquals(foreign.id(), ledger.findByBusinessKey(OTHER, "a").orElseThrow().handleId());

        List<LedgerSnapshot> pending = ledger.pending(HOLDER);
        assertEquals(2, pending.size());
        assertEquals(List.of("a", "b"), pending.stream().map(LedgerSnapshot::businessKey).toList(),
                "pending 按 createdAt 升序");
        assertEquals(List.of(second.id()), ledger.pending(HOLDER).stream()
                .filter(s -> s.businessKey().equals("b")).map(LedgerSnapshot::handleId).toList());
        assertTrue(ledger.pending(null).isEmpty());
        assertTrue(ledger.pending(UUID.randomUUID()).isEmpty());
        assertEquals(1, ledger.pending(OTHER).size());
    }

    @Test
    void pendingTracksSettleCommitAndRollback() {
        seedAll();
        LedgerRequest request = LedgerRequest.of(HOLDER, "flow", diamonds(1), ResourceLine.coins(10));
        LedgerHandle handle = ledger.begin(request);
        handle.settle(SettlementPlan.keepAll(request));

        LedgerSnapshot settled = ledger.pending(HOLDER).get(0);
        assertEquals(LedgerState.SETTLED, settled.state());
        assertNotNull(settled.plan());
        assertEquals(2, settled.plan().size());
        assertFalse(settled.terminal());

        handle.commit();
        assertTrue(ledger.pending(HOLDER).isEmpty(), "提交后不再出现在 pending 中");

        LedgerHandle second = ledger.begin(LedgerRequest.of(HOLDER, "flow-2", ResourceLine.coins(10)));
        second.rollback();
        assertTrue(ledger.pending(HOLDER).isEmpty(), "回滚后不再出现在 pending 中");
        assertEquals(0, ledger.openCount());
    }

    @Test
    void resumeReturnsActiveHandleAndRejectsUnknownIds() {
        seedAll();
        LedgerHandle handle = ledger.begin(LedgerRequest.of(HOLDER, "resume", diamonds(1)));

        assertSame(handle, ledger.resume(handle.id()), "活跃句柄直接返回原实例");

        TxException nullId = assertThrows(TxException.class, () -> ledger.resume(null));
        assertEquals(TxReason.UNKNOWN_HANDLE, nullId.reason());

        TxException unknown = assertThrows(TxException.class, () -> ledger.resume(UUID.randomUUID()));
        assertEquals(TxReason.UNKNOWN_HANDLE, unknown.reason());

        handle.commit();
        TxException afterCommit = assertThrows(TxException.class, () -> ledger.resume(handle.id()));
        assertEquals(TxReason.UNKNOWN_HANDLE, afterCommit.reason(),
                "内存账本不持久化快照，提交后无法再恢复");
    }
}
