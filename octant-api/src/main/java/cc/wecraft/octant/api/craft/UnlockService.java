package cc.wecraft.octant.api.craft;

import java.util.UUID;

/** 配方解锁策略；默认实现检查 Bukkit 玩家等级与权限。 */
@FunctionalInterface
public interface UnlockService {

    boolean unlocked(UUID playerId, Recipe recipe);

    default String reason(UUID playerId, Recipe recipe) {
        return "recipe locked: " + recipe.id();
    }
}
