package cc.wecraft.octant.api.tx;

/** 账本句柄的四个状态；除 {@code OPEN}/{@code SETTLED} 外都是终态。 */
public enum LedgerState {

    /** 已冻结并扣减资源，尚未决定保留比例。 */
    OPEN,

    /** 已确定保留比例，但还没提交或回滚。 */
    SETTLED,

    /** 已按计划释放，事务结束。 */
    COMMITTED,

    /** 已全额恢复，事务结束。 */
    ROLLED_BACK;

    /** 是否已到终态。 */
    public boolean terminal() {
        return this == COMMITTED || this == ROLLED_BACK;
    }
}
