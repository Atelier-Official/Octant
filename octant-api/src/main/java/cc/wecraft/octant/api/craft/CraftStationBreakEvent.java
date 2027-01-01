package cc.wecraft.octant.api.craft;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

/**
 * 玩家破坏已注册工位方块前触发。
 *
 * <p>取消事件可保护工位不被拆掉；不取消时 craft 不会自动回滚会话，业务需要
 * 在这里调用 {@code CraftService.cancel()} 或自行决定。事件不覆盖爆炸、
 * 活塞等非玩家破坏路径。</p>
 */
public final class CraftStationBreakEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String station;
    private final Block block;
    private boolean cancelled;

    public CraftStationBreakEvent(Player player, String station, Block block) {
        this.player = Objects.requireNonNull(player, "player");
        this.station = Objects.requireNonNull(station, "station");
        this.block = Objects.requireNonNull(block, "block");
    }

    public Player player() {
        return player;
    }

    public String station() {
        return station;
    }

    public Block block() {
        return block;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
