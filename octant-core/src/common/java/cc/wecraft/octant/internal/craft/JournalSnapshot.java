package cc.wecraft.octant.internal.craft;

import org.bukkit.inventory.ItemStack;

import java.util.UUID;

/**
 * 一次炼制事务开始前的玩家状态快照。
 *
 * <p>只在默认背包 journal 中使用；自定义 journal（经济、仓库、跨插件）不产生该快照，
 * 因此也不会写持久化日志。数组在构造时克隆，避免调用方后续修改影响落盘内容。</p>
 */
record JournalSnapshot(UUID playerId, ItemStack[] inventory, int totalExperience,
                       int level, float exp) {

    JournalSnapshot {
        inventory = inventory == null ? new ItemStack[0] : inventory.clone();
    }
}
