package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.Ledger;
import cc.wecraft.octant.api.tx.LedgerHandle;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.LedgerSnapshot;
import cc.wecraft.octant.api.tx.LedgerState;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.SettlementReceipt;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 账本状态机：把“冻结 → 结算 → 提交/回滚”的公共流程固定下来，资源操作留给子类。
 *
 * <p>子类只需要回答三件事：冻结时怎么扣、提交时怎么按比例退、回滚时怎么全恢复。
 * 状态校验、计划尺寸校验、句柄登记、快照查询与恢复都在这里做，避免两个实现各写一套。</p>
 *
 * <p>持久化子类通过 {@link #persisted(UUID)} / {@link #persistedPending(UUID)}
 * 提供崩溃残留快照；{@link #resume(UUID)} 把它们重新登记为活跃句柄。</p>
 */
public abstract class AbstractLedger implements Ledger {

    private final Map<UUID, Handle> open = new ConcurrentHashMap<>();

    @Override
    public final LedgerHandle begin(LedgerRequest request) {
        Objects.requireNonNull(request, "request");
        if (!request.businessKey().isEmpty()) {
            findByBusinessKey(request.holder(), request.businessKey())
                    .filter(snapshot -> !snapshot.terminal())
                    .ifPresent(snapshot -> {
                        throw new TxException(TxReason.DUPLICATE,
                                "ledger already open for " + request.businessKey()
                                        + " (" + snapshot.handleId() + ")");
                    });
        }
        Handle handle = new Handle(request);
        freeze(handle.id(), request);
        open.put(handle.id(), handle);
        return handle;
    }

    @Override
    public final int openCount() {
        return open.size();
    }

    @Override
    public final Optional<LedgerSnapshot> find(UUID handleId) {
        if (handleId == null) {
            return Optional.empty();
        }
        Handle active = open.get(handleId);
        if (active != null) {
            return Optional.of(active.snapshot());
        }
        return Optional.ofNullable(persisted(handleId));
    }

    @Override
    public final Optional<LedgerSnapshot> findByBusinessKey(UUID holder, String businessKey) {
        if (holder == null || businessKey == null || businessKey.isBlank()) {
            return Optional.empty();
        }
        for (Handle handle : open.values()) {
            if (handle.request.holder().equals(holder)
                    && handle.request.businessKey().equals(businessKey)) {
                return Optional.of(handle.snapshot());
            }
        }
        return Optional.ofNullable(persistedByBusinessKey(holder, businessKey));
    }

    @Override
    public final List<LedgerSnapshot> pending(UUID holder) {
        if (holder == null) {
            return List.of();
        }
        Map<UUID, LedgerSnapshot> result = new java.util.LinkedHashMap<>();
        for (Handle handle : open.values()) {
            if (handle.request.holder().equals(holder) && !handle.state.terminal()) {
                result.put(handle.id, handle.snapshot());
            }
        }
        for (LedgerSnapshot snapshot : persistedPending(holder)) {
            if (!snapshot.terminal()) {
                result.putIfAbsent(snapshot.handleId(), snapshot);
            }
        }
        List<LedgerSnapshot> snapshots = new ArrayList<>(result.values());
        snapshots.sort(Comparator.comparingLong(LedgerSnapshot::createdAt));
        return List.copyOf(snapshots);
    }

    @Override
    public final LedgerHandle resume(UUID handleId) {
        if (handleId == null) {
            throw new TxException(TxReason.UNKNOWN_HANDLE, "handle id is null");
        }
        Handle active = open.get(handleId);
        if (active != null) {
            return active;
        }
        LedgerSnapshot snapshot = persisted(handleId);
        if (snapshot == null) {
            throw new TxException(TxReason.UNKNOWN_HANDLE, "no ledger snapshot for " + handleId);
        }
        if (snapshot.terminal()) {
            throw new TxException(TxReason.ILLEGAL_STATE,
                    "ledger " + handleId + " is already " + snapshot.state());
        }
        Handle handle;
        try {
            handle = new Handle(snapshot);
        } catch (RuntimeException error) {
            throw new TxException(TxReason.UNKNOWN_HANDLE,
                    "ledger snapshot " + handleId + " cannot be resumed", error);
        }
        open.put(handle.id, handle);
        return handle;
    }

    /** 扣减请求中的全部资源；失败时必须自行恢复已扣部分。 */
    protected abstract void freeze(UUID handleId, LedgerRequest request);

    /** 按计划释放未保留部分。 */
    protected abstract void release(UUID handleId, LedgerRequest request, SettlementPlan plan);

    /** 全额恢复。 */
    protected abstract void restore(UUID handleId, LedgerRequest request);

    /** 状态变更通知：{@code SETTLED} 时带计划，其它状态计划可为空。默认不持久化。 */
    protected void onState(UUID handleId, LedgerState state, SettlementPlan plan) {
    }

    /** 按句柄读取持久化快照；不持久化的实现返回 {@code null}。 */
    protected LedgerSnapshot persisted(UUID handleId) {
        return null;
    }

    /** 列出该持有者持久化的未终结快照；不持久化的实现返回空。 */
    protected List<LedgerSnapshot> persistedPending(UUID holder) {
        return List.of();
    }

    /** 按业务键读取持久化快照；不持久化的实现返回 {@code null}。 */
    protected LedgerSnapshot persistedByBusinessKey(UUID holder, String businessKey) {
        return null;
    }

    private static String hash(SettlementPlan plan) {
        StringBuilder text = new StringBuilder(plan.size() * 4);
        for (int index = 0; index < plan.size(); index++) {
            text.append(plan.keepRatio(index)).append(',');
        }
        return Integer.toHexString(text.toString().hashCode()) + "-" + plan.size();
    }

    private final class Handle implements LedgerHandle {

        private final UUID id;
        private final LedgerRequest request;
        private final long createdAt;
        private volatile LedgerState state;
        private volatile SettlementPlan plan;
        private volatile long updatedAt;
        private volatile SettlementReceipt receipt;

        private Handle(LedgerRequest request) {
            this.id = UUID.randomUUID();
            this.request = request;
            this.createdAt = System.currentTimeMillis();
            this.updatedAt = this.createdAt;
            this.state = LedgerState.OPEN;
        }

        private Handle(LedgerSnapshot snapshot) {
            this.id = snapshot.handleId();
            this.request = snapshot.request();
            this.createdAt = snapshot.createdAt();
            this.updatedAt = snapshot.updatedAt();
            this.state = snapshot.state();
            this.plan = snapshot.plan();
        }

        private LedgerSnapshot snapshot() {
            return new LedgerSnapshot(id, request.holder(), request.businessKey(), state,
                    request.resources(), plan, createdAt, updatedAt);
        }

        @Override
        public UUID id() {
            return id;
        }

        @Override
        public LedgerRequest request() {
            return request;
        }

        @Override
        public LedgerState state() {
            return state;
        }

        @Override
        public SettlementReceipt settle(SettlementPlan settlement) {
            Objects.requireNonNull(settlement, "plan");
            if (state == LedgerState.COMMITTED || state == LedgerState.ROLLED_BACK) {
                throw new TxException(TxReason.ILLEGAL_STATE,
                        "ledger " + id + " is already " + state);
            }
            if (settlement.size() != request.size()) {
                throw new TxException(TxReason.ILLEGAL_STATE,
                        "settlement plan has " + settlement.size() + " line(s), request has "
                                + request.size());
            }
            plan = settlement;
            state = LedgerState.SETTLED;
            updatedAt = System.currentTimeMillis();
            receipt = SettlementReceipt.of(request, settlement, hash(settlement));
            onState(id, state, settlement);
            return receipt;
        }

        @Override
        public SettlementReceipt commit() {
            if (state == LedgerState.COMMITTED) {
                if (receipt == null) {
                    SettlementPlan effective = plan == null ? SettlementPlan.keepAll(request) : plan;
                    receipt = SettlementReceipt.of(request, effective, hash(effective));
                }
                return receipt;
            }
            if (state == LedgerState.ROLLED_BACK) {
                throw new TxException(TxReason.ILLEGAL_STATE, "ledger " + id + " was rolled back");
            }
            SettlementPlan effective = plan == null ? SettlementPlan.keepAll(request) : plan;
            release(id, request, effective);
            state = LedgerState.COMMITTED;
            updatedAt = System.currentTimeMillis();
            receipt = SettlementReceipt.of(request, effective, hash(effective));
            open.remove(id);
            onState(id, state, effective);
            return receipt;
        }

        @Override
        public SettlementReceipt rollback() {
            if (state == LedgerState.ROLLED_BACK) {
                if (receipt == null) {
                    receipt = SettlementReceipt.rollbackOf(request);
                }
                return receipt;
            }
            if (state == LedgerState.COMMITTED) {
                throw new TxException(TxReason.ILLEGAL_STATE, "ledger " + id + " is already committed");
            }
            restore(id, request);
            state = LedgerState.ROLLED_BACK;
            updatedAt = System.currentTimeMillis();
            receipt = SettlementReceipt.rollbackOf(request);
            open.remove(id);
            onState(id, state, null);
            return receipt;
        }
    }
}
