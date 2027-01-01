package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.craft.CraftJournal;
import cc.wecraft.octant.api.craft.CraftQuote;
import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Objects;

/**
 * 默认背包 journal：开始事务前克隆背包与经验，失败时恢复原始 ItemStack。
 *
 * <p>直接恢复快照比按 ItemRef 返还更安全，不会丢失附魔、耐久或厂商 NBT。默认实现
 * 只支持零费用；经济扣费由业务自定义 journal 与背包操作放在同一事务边界里。</p>
 */
public final class SimpleCraftJournal implements CraftJournal {

    private final CraftQuote quote;
    private final ItemService items;
    private Player player;
    private ItemStack[] inventoryBefore;
    private int totalExperienceBefore;
    private int levelBefore;
    private float expBefore;
    private boolean begun;
    private boolean committed;
    private boolean rolledBack;

    public SimpleCraftJournal(CraftQuote quote, ItemService items) {
        this.quote = Objects.requireNonNull(quote, "quote");
        this.items = Objects.requireNonNull(items, "items");
    }

    @Override
    public void begin() {
        requireMainThread();
        if (begun || committed || rolledBack) {
            throw new IllegalStateException("craft journal has already begun");
        }
        if (quote.fee() != 0) {
            throw new IllegalStateException("default craft journal supports fee=0 only; "
                    + "inject an economy-aware CraftJournal");
        }
        player = onlinePlayer();
        inventoryBefore = cloneStacks(player.getInventory().getContents());
        totalExperienceBefore = player.getTotalExperience();
        levelBefore = player.getLevel();
        expBefore = player.getExp();
        begun = true;
        try {
            for (ItemRef ingredient : quote.ingredients()) {
                if (!items.take(quote.playerId(), ingredient)) {
                    throw new IllegalStateException("missing ingredient: " + ingredient.key()
                            + " x" + ingredient.amount());
                }
            }
        } catch (RuntimeException | Error error) {
            try {
                rollback();
            } catch (RuntimeException rollbackError) {
                error.addSuppressed(rollbackError);
            }
            throw error;
        }
    }

    @Override
    public void commit() {
        commit("");
    }

    @Override
    public void commit(String quality) {
        requireMainThread();
        if (!begun || committed || rolledBack) {
            throw new IllegalStateException("craft journal is not open for commit");
        }
        player = onlinePlayer();
        for (ItemRef result : quote.resultsFor(quality)) {
            if (!items.give(quote.playerId(), result)) {
                throw new IllegalStateException("cannot create/give result: " + result.key()
                        + " x" + result.amount());
            }
        }
        if (quote.experience() > 0) {
            player.giveExp(quote.experience());
        }
        committed = true;
    }

    /** begin() 成功后导出的背包与经验快照，供持久化写盘。 */
    JournalSnapshot snapshot() {
        if (!begun) {
            throw new IllegalStateException("craft journal has not begun");
        }
        return new JournalSnapshot(quote.playerId(), inventoryBefore,
                totalExperienceBefore, levelBefore, expBefore);
    }

    @Override
    public void rollback() {
        requireMainThread();
        if (committed || rolledBack) {            return;
        }
        if (!begun) {
            rolledBack = true;
            return;
        }
        player = onlinePlayer();
        player.getInventory().setContents(cloneStacks(inventoryBefore));
        player.setTotalExperience(totalExperienceBefore);
        player.setLevel(levelBefore);
        player.setExp(expBefore);
        rolledBack = true;
    }

    private Player onlinePlayer() {
        Player online = Bukkit.getPlayer(quote.playerId());
        if (online == null) {
            throw new IllegalStateException("player is offline: " + quote.playerId());
        }
        return online;
    }

    private static ItemStack[] cloneStacks(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int index = 0; index < source.length; index++) {
            copy[index] = source[index] == null ? null : source[index].clone();
        }
        return copy;
    }

    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("craft journal must run on the Bukkit main thread");
        }
    }
}
