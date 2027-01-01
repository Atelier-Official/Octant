package cc.wecraft.octant.api.work;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/**
 * 读条开始事件；在主线程、会话入表之后同步触发。
 */
public final class WorkSessionStartedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final WorkSession session;

    public WorkSessionStartedEvent(WorkSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    public WorkSession session() {
        return session;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
