package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.craft.Recipe;
import cc.wecraft.octant.api.craft.UnlockService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;

/** 默认解锁策略：离线玩家只能使用无等级、无权限要求的配方。 */
public final class BukkitUnlockService implements UnlockService {

    @Override
    public boolean unlocked(UUID playerId, Recipe recipe) {
        if (playerId == null || recipe == null) {
            return false;
        }
        if (recipe.requiredLevel() == 0 && recipe.permission().isEmpty()) {
            return true;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return false;
        }
        return player.getLevel() >= recipe.requiredLevel()
                && (recipe.permission().isEmpty() || player.hasPermission(recipe.permission()));
    }

    @Override
    public String reason(UUID playerId, Recipe recipe) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return "player is offline; level/permission requirements cannot be checked";
        }
        if (player.getLevel() < recipe.requiredLevel()) {
            return "required level " + recipe.requiredLevel() + ", actual " + player.getLevel();
        }
        if (!recipe.permission().isEmpty() && !player.hasPermission(recipe.permission())) {
            return "missing permission: " + recipe.permission();
        }
        return "recipe locked: " + recipe.id();
    }
}
