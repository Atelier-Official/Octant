package cc.wecraft.octant.api.tx;

/**
 * tx 指标查询入口。
 *
 * <p>只读快照，不改变账本状态；命令与探针通过本服务读取计数、打开句柄数、
 * 票据数与幂等记录数。</p>
 */
public interface TxStatusService {

    /** 当前指标快照。 */
    TxStatus status();
}
