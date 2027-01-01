package cc.wecraft.octant.api.tx;

/**
 * tx 运行时指标快照，供 {@code /octant tx status} 与诊断使用。
 *
 * <p>计数从模块启用开始累计，进程重启归零；{@code failures} 统计
 * {@code begin/settle/commit/rollback} 抛出的异常次数。重复 {@code commit}
 * 按调用次数计数，不代表资源被重复释放。</p>
 *
 * @param begins           成功的 begin 次数
 * @param settles           settle 调用次数
 * @param commits           commit 调用次数
 * @param rollbacks         rollback 调用次数
 * @param failures          begin/settle/commit/rollback 抛异常次数
 * @param openHandles       当前未结束句柄数
 * @param tickets           当前在库票据数
 * @param idempotencyClaims 当前幂等记录数
 * @param ledgerPresent     账本是否已注册
 * @param recovery          {@code automatic} 或 {@code business}
 */
public record TxStatus(long begins, long settles, long commits, long rollbacks, long failures,
                       int openHandles, int tickets, int idempotencyClaims,
                       boolean ledgerPresent, String recovery) {
}
