package cc.wecraft.octant.api.tx;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 资源账本：冻结、结算、提交与回滚。
 *
 * <p>只描述机制，不描述玩法：不知道配方、成功率、品质，也不知道资源是材料还是钱。
 * 业务先算好清单交给 {@link #begin(LedgerRequest)}，成功时
 * {@link LedgerHandle#settle(SettlementPlan)} 全保留再提交，失败时按比例保留，
 * 取消时 {@link LedgerHandle#rollback()} 全额恢复。</p>
 *
 * <p>线程模型：主线程。实现可以在主线程做背包快照与经济调用；异步调用抛
 * {@link TxException} 而不是静默降级。</p>
 */
public interface Ledger {

    /**
     * 冻结并扣减请求中的全部资源。
     *
     * <p>任一行扣减失败时实现必须自行恢复已扣部分，再抛出 {@link TxException}；
     * 调用方拿不到句柄，也就不需要再回滚。同一 {@code holder + businessKey}
     * 已有未终结句柄时抛 {@link TxReason#DUPLICATE}，不会重复冻结。</p>
     */
    LedgerHandle begin(LedgerRequest request);

    /** 当前未结束的句柄数，用于诊断与探针。 */
    int openCount();

    /** 按句柄 ID 查询，含已终结但仍可查的实现；查不到返回空。 */
    default Optional<LedgerSnapshot> find(UUID handleId) {
        throw new TxException(TxReason.UNSUPPORTED, "ledger snapshots are not supported");
    }

    /** 按持有者与业务键查询；{@code businessKey} 为空时返回空。 */
    default Optional<LedgerSnapshot> findByBusinessKey(UUID holder, String businessKey) {
        throw new TxException(TxReason.UNSUPPORTED, "business-key lookup is not supported");
    }

    /** 列出该持有者所有未终结快照，按创建时间升序。 */
    default List<LedgerSnapshot> pending(UUID holder) {
        throw new TxException(TxReason.UNSUPPORTED, "pending snapshots are not supported");
    }

    /**
     * 重新打开一个持久化的 {@code OPEN}/{@code SETTLED} 句柄。
     *
     * <p>仅用于崩溃恢复：业务查到快照后决定结算或回滚。已终结句柄抛
     * {@link TxReason#ILLEGAL_STATE}。</p>
     */
    default LedgerHandle resume(UUID handleId) {
        throw new TxException(TxReason.UNSUPPORTED, "resume is not supported");
    }
}
