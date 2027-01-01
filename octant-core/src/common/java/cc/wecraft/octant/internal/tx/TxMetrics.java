package cc.wecraft.octant.internal.tx;

import java.util.concurrent.atomic.LongAdder;

/**
 * 账本操作计数；只在主线程累加，LongAdder 仅用于安全发布。
 */
public final class TxMetrics {

    private final LongAdder begins = new LongAdder();
    private final LongAdder settles = new LongAdder();
    private final LongAdder commits = new LongAdder();
    private final LongAdder rollbacks = new LongAdder();
    private final LongAdder failures = new LongAdder();

    public void begun() {
        begins.increment();
    }

    public void settled() {
        settles.increment();
    }

    public void committed() {
        commits.increment();
    }

    public void rolledBack() {
        rollbacks.increment();
    }

    public void failed() {
        failures.increment();
    }

    public long begins() {
        return begins.sum();
    }

    public long settles() {
        return settles.sum();
    }

    public long commits() {
        return commits.sum();
    }

    public long rollbacks() {
        return rollbacks.sum();
    }

    public long failures() {
        return failures.sum();
    }
}

