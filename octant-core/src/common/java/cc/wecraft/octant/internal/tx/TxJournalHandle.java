package cc.wecraft.octant.internal.tx;

import java.util.Objects;

/**
 * tx 事务日志内部句柄：只给 {@code /octant flush}、{@code /octant doctor}
 * 与 {@code /octant dump} 读取队列状态，不进入公开 API。
 *
 * <p>挂在服务表 {@code ServiceRegistry} 上，模块关闭时随 {@link TxModule}
 * 注销；不属于下游契约，因此 {@code docs/api-snapshot.txt} 不包含它。</p>
 */
public final class TxJournalHandle {

    private final LedgerStore store;
    private final String mode;

    public TxJournalHandle(LedgerStore store, String mode) {
        this.store = store;
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    /** {@code sync}、{@code async} 或 {@code off}（journal 关闭或账本未启用）。 */
    public String mode() {
        return mode;
    }

    /** 当前 journal 目录中的快照文件数（含上次崩溃残留）。 */
    public int snapshots() {
        return store == null ? 0 : store.size();
    }

    /** 等待异步写队列清空；sync 与 off 立即返回。 */
    public void flush() {
        if (store != null) {
            store.flush();
        }
    }
}
