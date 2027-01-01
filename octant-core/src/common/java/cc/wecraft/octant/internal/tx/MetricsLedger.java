package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.Ledger;
import cc.wecraft.octant.api.tx.LedgerHandle;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.LedgerSnapshot;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.SettlementReceipt;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 账本指标装饰器：统计 begin/settle/commit/rollback 与异常次数。
 *
 * <p>不改变资源语义，只把句柄包一层；查询类方法直接透传。resume 返回的
 * 句柄也会被包装，恢复后的结算同样进入计数。</p>
 */
public final class MetricsLedger implements Ledger {

    private final Ledger delegate;
    private final TxMetrics metrics;

    public MetricsLedger(Ledger delegate, TxMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public LedgerHandle begin(LedgerRequest request) {
        try {
            LedgerHandle handle = delegate.begin(request);
            metrics.begun();
            return new MetricsHandle(handle, metrics);
        } catch (RuntimeException error) {
            metrics.failed();
            throw error;
        }
    }

    @Override
    public int openCount() {
        return delegate.openCount();
    }

    @Override
    public Optional<LedgerSnapshot> find(UUID handleId) {
        return delegate.find(handleId);
    }

    @Override
    public Optional<LedgerSnapshot> findByBusinessKey(UUID holder, String businessKey) {
        return delegate.findByBusinessKey(holder, businessKey);
    }

    @Override
    public List<LedgerSnapshot> pending(UUID holder) {
        return delegate.pending(holder);
    }

    @Override
    public LedgerHandle resume(UUID handleId) {
        return new MetricsHandle(delegate.resume(handleId), metrics);
    }

    private static final class MetricsHandle implements LedgerHandle {

        private final LedgerHandle delegate;
        private final TxMetrics metrics;

        private MetricsHandle(LedgerHandle delegate, TxMetrics metrics) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
            this.metrics = Objects.requireNonNull(metrics, "metrics");
        }

        @Override
        public UUID id() {
            return delegate.id();
        }

        @Override
        public LedgerRequest request() {
            return delegate.request();
        }

        @Override
        public cc.wecraft.octant.api.tx.LedgerState state() {
            return delegate.state();
        }

        @Override
        public SettlementReceipt settle(SettlementPlan plan) {
            try {
                SettlementReceipt receipt = delegate.settle(plan);
                metrics.settled();
                return receipt;
            } catch (RuntimeException error) {
                metrics.failed();
                throw error;
            }
        }

        @Override
        public SettlementReceipt commit() {
            try {
                SettlementReceipt receipt = delegate.commit();
                metrics.committed();
                return receipt;
            } catch (RuntimeException error) {
                metrics.failed();
                throw error;
            }
        }

        @Override
        public SettlementReceipt rollback() {
            try {
                SettlementReceipt receipt = delegate.rollback();
                metrics.rolledBack();
                return receipt;
            } catch (RuntimeException error) {
                metrics.failed();
                throw error;
            }
        }
    }
}
