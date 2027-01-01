package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.Objects;

/**
 * 位置键与几何小工具。
 *
 * <p>方块键和区块键用于配置索引、冷却表、区域缓存等“按位置聚合”的场景；
 * 统一格式为 {@code world:x:y:z} 与 {@code world:chunkX:chunkZ}。世界名按
 * {@link World#getName()} 原样写入，因此世界名本身不应包含冒号。</p>
 *
 * <p>只有 {@link #sameBlock(Location, Location)} 接受 null 并返回 false；
 * 其他方法要求位置非空且世界已加载，避免把 null 世界静默写成
 * {@code null:x:y:z}。</p>
 */
public final class Locations {

    private Locations() {
    }

    /**
     * 方块键：{@code world:x:y:z}，坐标按方块取整。
     */
    public static String blockKey(Location location) {
        World world = requireWorld(location);
        return world.getName() + ':' + location.getBlockX()
                + ':' + location.getBlockY() + ':' + location.getBlockZ();
    }

    /**
     * 区块键：{@code world:chunkX:chunkZ}，负坐标同样按向下取整。
     */
    public static String chunkKey(Location location) {
        World world = requireWorld(location);
        return world.getName() + ':' + (location.getBlockX() >> 4)
                + ':' + (location.getBlockZ() >> 4);
    }

    /**
     * 返回方块中心点：X/Z 加 0.5，Y 与朝向保持不变。
     */
    public static Location center(Location location) {
        requireWorld(location);
        Location result = location.clone();
        result.setX(location.getBlockX() + 0.5D);
        result.setZ(location.getBlockZ() + 0.5D);
        return result;
    }

    /**
     * 两个位置是否在同一世界的同一方块；任一为 null 或世界不同返回 false。
     */
    public static boolean sameBlock(Location left, Location right) {
        if (left == null || right == null || !sameWorld(left, right)) {
            return false;
        }
        return left.getBlockX() == right.getBlockX()
                && left.getBlockY() == right.getBlockY()
                && left.getBlockZ() == right.getBlockZ();
    }

    /**
     * 距离平方；跨世界返回 {@link Double#POSITIVE_INFINITY}，不抛异常。
     */
    public static double distanceSquared(Location left, Location right) {
        Objects.requireNonNull(left, "left");
        Objects.requireNonNull(right, "right");
        if (!sameWorld(left, right)) {
            return Double.POSITIVE_INFINITY;
        }
        double deltaX = left.getX() - right.getX();
        double deltaY = left.getY() - right.getY();
        double deltaZ = left.getZ() - right.getZ();
        return deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
    }

    /**
     * 是否在球形半径内；半径按方块坐标计算，负数或非有限半径返回 false。
     */
    public static boolean within(Location left, Location right, double radius) {
        if (!Double.isFinite(radius) || radius < 0.0D) {
            return false;
        }
        return distanceSquared(left, right) <= radius * radius;
    }

    private static World requireWorld(Location location) {
        Objects.requireNonNull(location, "location");
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("location has no world");
        }
        return world;
    }

    private static boolean sameWorld(Location left, Location right) {
        World leftWorld = left.getWorld();
        World rightWorld = right.getWorld();
        if (leftWorld == null || rightWorld == null) {
            return false;
        }
        return leftWorld.getUID().equals(rightWorld.getUID());
    }
}
