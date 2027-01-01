package cc.wecraft.octant.api.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 在线玩家查找。
 *
 * <p>只做“按名字/UUID 找在线玩家”这一件事，避免下游反复写
 * {@code Bukkit.getPlayer(name) != null} 和空名字判断。所有方法都应在
 * 主线程调用；离线玩家查询涉及阻塞 IO，不在本工具范围内。</p>
 */
public final class Players {

    private Players() {
    }

    /**
     * 按精确名字查找在线玩家；空名字或不存在返回空。
     */
    public static Optional<Player> online(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(Bukkit.getPlayerExact(name.trim()));
    }

    /**
     * 按 UUID 查找在线玩家；null 或不在线返回空。
     */
    public static Optional<Player> online(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(Bukkit.getPlayer(playerId));
    }

    /**
     * 指定 UUID 是否在线。
     */
    public static boolean isOnline(UUID playerId) {
        return online(playerId).isPresent();
    }

    /**
     * 查找以指定位置为球心、指定半径内的在线玩家。
     *
     * <p>先用世界实体包围盒粗筛，再按球形距离过滤；只返回同世界玩家，结果按
     * 服务端实体顺序排列且不可变。位置为空、世界未加载、半径非有限或为负时
     * 返回空列表。</p>
     */
    public static List<Player> nearby(Location center, double radius) {
        return nearby(center, radius, player -> true);
    }

    /**
     * 在球形半径内按谓词筛选在线玩家；谓词不得修改玩家状态。
     */
    public static List<Player> nearby(Location center, double radius, Predicate<Player> filter) {
        return Entities.nearby(center, radius, Player.class, filter);
    }

    /**
     * 当前在线玩家快照，返回不可变列表。
     */
    public static List<Player> online() {
        return List.copyOf(Bukkit.getOnlinePlayers());
    }
}
