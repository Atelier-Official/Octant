package cc.wecraft.octant.api.tx;

import java.util.UUID;

/**
 * 一个已冻结的账本句柄。
 *
 * <p>状态机：{@code OPEN → SETTLED → COMMITTED}，或从任一未终态 {@code → ROLLED_BACK}。
 * {@code settle} 只记录计划，不立即返还；真正的返还发生在 {@code commit}。这样
 * 回滚永远是“恢复原状”，不会与已释放的部分打架。</p>
 *
 * <p>终态幂等：重复 {@code commit} 返回第一次的回执，不再释放；重复 {@code rollback}
 * 同理；已提交后调用 {@code rollback} 抛 {@link TxReason#ILLEGAL_STATE}。</p>
 */
public interface LedgerHandle {

    /** 句柄 ID，用于日志与业务侧对账。 */
    UUID id();

    /** 原始请求，只读。 */
    LedgerRequest request();

    LedgerState state();

    /**
     * 指定保留比例，进入 {@code SETTLED}，并返回按计划计算的回执。
     *
     * <p>可以重复调用覆盖上一次计划，直到 {@code commit}/{@code rollback}。
     * 回执中的释放行是计划预览，不代表资源已退回。</p>
     */
    SettlementReceipt settle(SettlementPlan plan);

    /** 按当前计划释放剩余资源，进入 {@code COMMITTED}，返回最终回执；重复调用返回同一回执。 */
    SettlementReceipt commit();

    /**
     * 恢复全部资源，进入 {@code ROLLED_BACK}，返回全额释放回执。
     *
     * <p>重复调用返回第一次回执；已提交的句柄不能再回滚。</p>
     */
    SettlementReceipt rollback();
}
