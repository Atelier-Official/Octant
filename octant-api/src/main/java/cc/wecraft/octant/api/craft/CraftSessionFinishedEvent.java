package cc.wecraft.octant.api.craft;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;
import java.util.UUID;

/**
 * 一次炼制会话结束时触发的事件，覆盖成功、失败与取消三种终态。
 *
 * <p>触发时机在会话状态落定、工位锁与 journal 均已释放之后，监听器可以安全地
 * 查询会话、读取品质，或为同一玩家启动下一次炼制。事件同步在主线程发出；
 * 监听器抛出的异常会被服务记录为警告，不会改写已结算的会话结果。</p>
 *
 * <p>下游用它做统计、掉落追加或给玩家发提示时，只需判断 {@link #successful()}，
 * 不要在监听器里再次调用 {@code complete()}。事件类放在 API 模块，下游只需
 * 编译依赖 {@code octant-api}，不必依赖核心实现。</p>
 */
public final class CraftSessionFinishedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final CraftSession session;

    public CraftSessionFinishedEvent(CraftSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    public CraftSession session() {
        return session;
    }

    public Recipe recipe() {
        return session.quote().recipe();
    }

    public String recipeId() {
        return recipe().id();
    }

    public UUID playerId() {
        return session.playerId();
    }

    public String station() {
        return session.station();
    }

    public CraftSessionState state() {
        return session.state();
    }

    /** 仅 COMPLETED 为 true；取消与失败都为 false。 */
    public boolean successful() {
        return session.state() == CraftSessionState.COMPLETED;
    }

    /** 成功掷出的品质；失败/取消时为空字符串。 */
    public String quality() {
        return session.quality();
    }

    /** 失败或回滚异常摘要；成功与正常取消时为空字符串。 */
    public String failure() {
        return session.failure();
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
