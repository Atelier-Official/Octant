package cc.wecraft.octant.api.work;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/**
 * 读条结束事件：完成、取消或业务标记失败时触发一次。
 *
 * <p>监听方按 {@link WorkSession#state()} 分支；{@code reason} 是取消/失败时
 * 业务传入的说明，完成时为空串。事件同步触发，异常不会回滚已推进的进度。</p>
 */
public final class WorkSessionFinishedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final WorkSession session;
    private final String reason;

    public WorkSessionFinishedEvent(WorkSession session, String reason) {
        this.session = Objects.requireNonNull(session, "session");
        this.reason = reason == null ? "" : reason;
    }

    public WorkSession session() {
        return session;
    }

    public String reason() {
        return reason;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
