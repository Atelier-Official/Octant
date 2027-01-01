package cc.wecraft.octant.api.item;

import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 原始 {@link ItemStack} 的背包统计、扣除与发放。
 *
 * <p>与 {@link ItemService#take(java.util.UUID, ItemRef)} 的分工：本类处理
 * 调用方自己构造的物品堆（活动奖励、技能火焰、菜单占位等），不解析
 * {@link ItemRef}，也不涉及来源注册表。玩家背包只统计主存储区 36 格，
 * <b>不含盔甲与副手</b>；需要连盔甲/副手一起扣的场景仍应走
 * {@code ItemService.take}。</p>
 *
 * <p>所有方法都只应在主线程调用；谓词不得修改传入的物品堆。扣除按槽位
 * 顺序进行，数量不足时返回实际扣除数，不做“整单失败”回滚。</p>
 */
public final class Inventories {

    private Inventories() {
    }

    /**
     * 统计与样板同种的物品总数；空样板返回 0。
     */
    public static int count(Inventory inventory, ItemStack prototype) {
        return count(inventory, stack -> ItemStacks.matches(stack, prototype));
    }

    /**
     * 按谓词统计物品总数；空槽不参与。
     */
    public static int count(Inventory inventory, Predicate<ItemStack> filter) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(filter, "filter");
        int total = 0;
        for (ItemStack stack : snapshot(inventory)) {
            if (!ItemStacks.isAir(stack) && filter.test(stack)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /**
     * 从背包扣除指定数量的同种物品，返回实际扣除数。
     *
     * <p>数量不足时只扣能扣的部分；{@code amount <= 0} 返回 0。</p>
     */
    public static int remove(Inventory inventory, ItemStack prototype, int amount) {
        return remove(inventory, stack -> ItemStacks.matches(stack, prototype), amount);
    }

    /**
     * 按谓词从背包扣除，返回实际扣除数。
     */
    public static int remove(Inventory inventory, Predicate<ItemStack> filter, int amount) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(filter, "filter");
        if (amount <= 0) {
            return 0;
        }

        ItemStack[] contents = snapshot(inventory);
        int remaining = amount;
        int removed = 0;
        for (int slot = 0; slot < contents.length && remaining > 0; slot++) {
            ItemStack stack = contents[slot];
            if (ItemStacks.isAir(stack) || !filter.test(stack)) {
                continue;
            }
            int take = Math.min(remaining, stack.getAmount());
            int left = stack.getAmount() - take;
            if (left <= 0) {
                inventory.setItem(slot, null);
            } else {
                ItemStack replacement = stack.clone();
                replacement.setAmount(left);
                inventory.setItem(slot, replacement);
            }
            remaining -= take;
            removed += take;
        }
        return removed;
    }

    /**
     * 主存储区的空槽数量；玩家背包不含盔甲与副手。
     */
    public static int freeSlots(Inventory inventory) {
        Objects.requireNonNull(inventory, "inventory");
        int free = 0;
        for (ItemStack stack : snapshot(inventory)) {
            if (ItemStacks.isAir(stack)) {
                free++;
            }
        }
        return free;
    }

    /**
     * 是否还能放下整份物品，包含可叠加的未满堆。
     *
     * <p>按物品自身的最大堆叠数计算；空物品恒为 true。</p>
     */
    public static boolean hasSpace(Inventory inventory, ItemStack stack) {
        Objects.requireNonNull(inventory, "inventory");
        if (ItemStacks.isAir(stack)) {
            return true;
        }
        int maxStackSize = Math.max(1, stack.getMaxStackSize());
        int capacity = 0;
        for (ItemStack current : snapshot(inventory)) {
            if (ItemStacks.isAir(current)) {
                capacity += maxStackSize;
            } else if (current.isSimilar(stack)) {
                capacity += Math.max(0, maxStackSize - current.getAmount());
            }
            if (capacity >= stack.getAmount()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 发放物品；背包放不下的部分掉落在玩家脚下，返回掉落数量。
     *
     * <p>入包部分走 {@link PlayerInventory#addItem(ItemStack...)}，会自动
     * 填满可叠加的未满堆；掉落使用 {@code dropItemNaturally}，因此落点有
     * 原版的随机偏移。空物品返回 0。</p>
     */
    public static int addOrDrop(Player player, ItemStack stack) {
        Objects.requireNonNull(player, "player");
        if (ItemStacks.isAir(stack)) {
            return 0;
        }

        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(stack.clone());
        int dropped = 0;
        for (ItemStack leftover : leftovers.values()) {
            if (ItemStacks.isAir(leftover)) {
                continue;
            }
            dropped += leftover.getAmount();
            player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
        return dropped;
    }

    private static ItemStack[] snapshot(Inventory inventory) {
        return inventory instanceof PlayerInventory
                ? inventory.getStorageContents()
                : inventory.getContents();
    }
}
