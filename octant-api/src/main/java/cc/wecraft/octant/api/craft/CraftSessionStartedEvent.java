package cc.wecraft.octant.api.craft;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;
import java.util.UUID;

/**
 * 一次炼制会话进入 RUNNING 时触发的事件。
 *
 * <p>触发时机在 journal 事务开始、工位锁占用之后，{@code start()} 返回之前；
 * 0 tick 会话会在同一调用栈内紧接着发出 {@link CraftSessionFinishedEvent}。
 * 下游可用它建立读条占位、播放开工动画或写入统计；进度通过
 * {@link CraftSession#progress()} 读取，终态统一由 Finished 事件收口。</p>
 *
 * <p>事件同步在主线程发出；监听器异常只记录警告，不会中断会话启动。</p>
 */
public final class CraftSessionStartedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final CraftSession session;

    public CraftSessionStartedEvent(CraftSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    public CraftSession session() {
        return session;
    }

    public CraftQuote quote() {
        return session.quote();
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

    /** 预计读条时长（tick）；0 表示启动即结算。 */
    public long durationTicks() {
        return session.quote().durationTicks();
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
