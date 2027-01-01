package cc.wecraft.octant.api.craft;

/**
 * 一次炼制的副作用边界。
 *
 * <p>{@code begin()} 必须原子地预留/扣除材料与费用；{@code commit()} 发放产物与经验；
 * {@code rollback()} 处理尚未提交的取消或失败；{@code compensate()} 处理 commit
 * 中途失败后的补偿。所有方法都在主线程调用，实现必须保证重复回滚不会重复返还。</p>
 *
 * <p>自定义仓库、经济或跨插件事务可通过 {@link CraftService#start(CraftQuote, CraftJournal)}
 * 注入。默认实现只支持在线玩家背包、零费用和内存快照，不提供崩溃后的耐久恢复。</p>
 */
public interface CraftJournal {

    void begin();

    void commit();

    /**
     * 带品质的提交入口：服务在成功率与品质掷骰之后调用它。
     *
     * <p>默认实现转调 {@link #commit()}，因此已有 journal 不受影响；需要按品质给不同
     * 产物的实现应覆盖本方法，用 {@link CraftQuote#resultsFor(String)} 取对应档位。</p>
     */
    default void commit(String quality) {
        commit();
    }

    void rollback();

    default void compensate() {
        rollback();
    }
}
