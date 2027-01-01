package cc.wecraft.octant.api.util;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * 区块与边界工具。
 *
 * <p>解决三个每次都要重写的问题：坐标属于哪个区块、这个区块到底加载了没有、
 * 传送到边界外时怎么把人拉回来。区块坐标统一按 {@code >> 4} 向下取整，与
 * {@link Locations#chunkKey(Location)} 完全一致，负坐标不会错一格。</p>
 *
 * <p>所有查询都是只读的：只问“加载了吗”，不触发区块加载。{@link #highestY}
 * 与 {@link #surface} 在区块未加载时返回空值而不是把区块拉起来，避免一次技能
 * 判定顺手加载几百个区块。</p>
 *
 * <p>null 位置、null 世界、未加载区块统一返回 false 或空值，不抛异常；
 * 只有 {@link #clampToBorder(Location, double)} 需要世界信息，位置无世界时抛
 * {@link IllegalArgumentException}。</p>
 */
public final class Chunks {

    private static final int CHUNK_SHIFT = 4;
    private static final int CHUNK_SIZE = 1 << CHUNK_SHIFT;
    private static final double CHUNK_CENTER_OFFSET = CHUNK_SIZE / 2.0D;

    private Chunks() {
    }

    /**
     * 浮点 X 坐标所属的区块 X，按向下取整；与 {@code getBlockX() >> 4} 等价。
     */
    public static int chunkX(double blockX) {
        return ((int) Math.floor(blockX)) >> CHUNK_SHIFT;
    }

    /**
     * 浮点 Z 坐标所属的区块 Z，按向下取整。
     */
    public static int chunkZ(double blockZ) {
        return ((int) Math.floor(blockZ)) >> CHUNK_SHIFT;
    }

    /**
     * 位置所在区块是否已加载；null 位置或 null 世界返回 false。
     */
    public static boolean isLoaded(Location location) {
        if (location == null) {
            return false;
        }
        World world = location.getWorld();
        if (world == null) {
            return false;
        }
        return world.isChunkLoaded(chunkX(location.getX()), chunkZ(location.getZ()));
    }

    /**
     * 按方块坐标判断所在区块是否已加载；null 世界返回 false。
     */
    public static boolean isLoaded(World world, int blockX, int blockZ) {
        if (world == null) {
            return false;
        }
        return world.isChunkLoaded(blockX >> CHUNK_SHIFT, blockZ >> CHUNK_SHIFT);
    }

    /**
     * 按区块坐标判断是否已加载；null 世界返回 false。
     */
    public static boolean isLoadedChunk(World world, int chunkX, int chunkZ) {
        return world != null && world.isChunkLoaded(chunkX, chunkZ);
    }

    /**
     * 区块几何中心的 X/Z（区块起点加 8），Y 与朝向保持不变。
     *
     * <p>纯坐标计算，不检查世界，也不要求区块已加载。</p>
     */
    public static Location center(Location location) {
        Objects.requireNonNull(location, "location");
        Location result = location.clone();
        result.setX(chunkX(location.getX()) * CHUNK_SIZE + CHUNK_CENTER_OFFSET);
        result.setZ(chunkZ(location.getZ()) * CHUNK_SIZE + CHUNK_CENTER_OFFSET);
        return result;
    }

    /**
     * 该列最高非空气方块的 Y；位置为空、世界为空或区块未加载时返回空。
     *
     * <p>使用 {@link HeightMap#MOTION_BLOCKING}，树叶算遮挡、水面与花草不算。</p>
     */
    public static OptionalInt highestY(Location location) {
        if (!isLoaded(location)) {
            return OptionalInt.empty();
        }
        World world = location.getWorld();
        int y = world.getHighestBlockYAt(location.getBlockX(), location.getBlockZ(),
                HeightMap.MOTION_BLOCKING);
        return OptionalInt.of(y);
    }

    /**
     * 可站立的地面位置：X/Z 取方块中心，Y 取最高方块上方一格。
     *
     * <p>区块未加载返回空。它只保证“脚下这一格是地面之上”，不判断头顶空间、
     * 不排除岩浆与仙人掌；落点安全性仍由业务按 {@link Blocks} 判断。</p>
     */
    public static Optional<Location> surface(Location location) {
        OptionalInt top = highestY(location);
        if (top.isEmpty()) {
            return Optional.empty();
        }
        Location result = location.clone();
        result.setX(Math.floor(location.getX()) + 0.5D);
        result.setZ(Math.floor(location.getZ()) + 0.5D);
        result.setY(top.getAsInt() + 1.0D);
        return Optional.of(result);
    }

    /**
     * 位置是否在世界边界内；null 位置、null 世界返回 false。
     */
    public static boolean isInsideBorder(Location location) {
        if (location == null) {
            return false;
        }
        World world = location.getWorld();
        if (world == null) {
            return false;
        }
        return world.getWorldBorder().isInside(location);
    }

    /**
     * 把位置夹到世界边界内，X/Z 各留 {@code margin} 格余量，Y 与朝向不变。
     *
     * <p>这是“拉回边界”而不是“拒绝”：位置本来就在边界内时返回克隆。
     * {@code margin} 为负或非有限值时按 0 处理；余量大于半个边界时夹到边界中心。</p>
     */
    public static Location clampToBorder(Location location, double margin) {
        Objects.requireNonNull(location, "location");
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("location has no world");
        }
        double safeMargin = Double.isFinite(margin) && margin > 0.0D ? margin : 0.0D;
        WorldBorder border = world.getWorldBorder();
        Location borderCenter = border.getCenter();
        double limit = Math.max(0.0D, border.getSize() / 2.0D - safeMargin);
        Location result = location.clone();
        result.setX(clamp(location.getX(), borderCenter.getX() - limit, borderCenter.getX() + limit));
        result.setZ(clamp(location.getZ(), borderCenter.getZ() - limit, borderCenter.getZ() + limit));
        return result;
    }

    /**
     * 从位置所在区块向外按环查找最近的已加载区块，返回其中心位置（保持原 Y）。
     *
     * <p>{@code chunkRadius} 是搜索的区块半径，0 只查当前区块，负数返回空。
     * 同一环内的返回顺序不保证严格最近，只保证“半径更小的环优先”；用于传送
     * 兜底时通常已经够用。</p>
     */
    public static Optional<Location> nearestLoaded(Location location, int chunkRadius) {
        Objects.requireNonNull(location, "location");
        World world = location.getWorld();
        if (world == null || chunkRadius < 0) {
            return Optional.empty();
        }
        int originX = chunkX(location.getX());
        int originZ = chunkZ(location.getZ());
        for (int ring = 0; ring <= chunkRadius; ring++) {
            for (int deltaX = -ring; deltaX <= ring; deltaX++) {
                for (int deltaZ = -ring; deltaZ <= ring; deltaZ++) {
                    if (Math.max(Math.abs(deltaX), Math.abs(deltaZ)) != ring) {
                        continue;
                    }
                    int targetX = originX + deltaX;
                    int targetZ = originZ + deltaZ;
                    if (!world.isChunkLoaded(targetX, targetZ)) {
                        continue;
                    }
                    Location center = location.clone();
                    center.setX(targetX * CHUNK_SIZE + CHUNK_CENTER_OFFSET);
                    center.setZ(targetZ * CHUNK_SIZE + CHUNK_CENTER_OFFSET);
                    return Optional.of(center);
                }
            }
        }
        return Optional.empty();
    }

    private static double clamp(double value, double min, double max) {
        return Math.min(max, Math.max(min, value));
    }
}
