package cc.wecraft.octant.api.craft;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;

import java.util.Objects;

/**
 * 玩家右键已注册工位方块时触发。
 *
 * <p>事件在主线程同步发出，已经过滤掉副手重复、非右键方块和未允许的潜行交互。
 * 监听器通常在这里打开配方菜单，然后调用 {@link #setCancelled(boolean)} 阻止
 * 原版方块界面（例如酿造台 GUI）。craft 本身不会自动打开任何菜单。</p>
 */
public final class CraftStationInteractEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String station;
    private final Block block;
    private final EquipmentSlot hand;
    private final boolean sneaking;
    private boolean cancelled;

    public CraftStationInteractEvent(Player player, String station, Block block,
                                     EquipmentSlot hand, boolean sneaking) {
        this.player = Objects.requireNonNull(player, "player");
        this.station = Objects.requireNonNull(station, "station");
        this.block = Objects.requireNonNull(block, "block");
        this.hand = Objects.requireNonNull(hand, "hand");
        this.sneaking = sneaking;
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

    public EquipmentSlot hand() {
        return hand;
    }

    public boolean sneaking() {
        return sneaking;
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
