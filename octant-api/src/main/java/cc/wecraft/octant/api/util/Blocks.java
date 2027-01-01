package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;

import java.util.Objects;

/**
 * 方块只读判断与位置换算。
 *
 * <p>用于技能落点、区域效果、安全传送和菜单占位方块：统一“空气/液体/固体/可穿过”
 * 口径，并提供方块中心与相邻方块查询。除 {@link #relative} 返回目标方块引用外，
 * 本类不修改世界。</p>
 */
public final class Blocks {

    private Blocks() {
    }

    /**
     * 是否空气；null 视为空气，包含洞穴空气与虚空空气。
     */
    public static boolean isAir(Block block) {
        return block == null || block.isEmpty() || block.getType().isAir();
    }

    /**
     * 是否液体；null 返回 false。
     */
    public static boolean isLiquid(Block block) {
        return block != null && block.isLiquid();
    }

    /**
     * 是否固体；null 返回 false。
     */
    public static boolean isSolid(Block block) {
        return block != null && block.getType().isSolid();
    }

    /**
     * 是否可穿过；null 返回 false。
     */
    public static boolean isPassable(Block block) {
        return block != null && block.isPassable();
    }

    /**
     * 方块中心点，X/Y/Z 都取方块中心；空方块或世界未加载抛异常。
     */
    public static Location center(Block block) {
        Objects.requireNonNull(block, "block");
        Location center = Locations.center(block.getLocation());
        center.setY(block.getY() + 0.5D);
        return center;
    }

    /**
     * 两个方块是否在同一世界的同一坐标；任一为空返回 false。
     */
    public static boolean sameBlock(Block left, Block right) {
        if (left == null || right == null) {
            return false;
        }
        World leftWorld = left.getWorld();
        World rightWorld = right.getWorld();
        if (leftWorld == null || rightWorld == null
                || !leftWorld.getUID().equals(rightWorld.getUID())) {
            return false;
        }
        return left.getX() == right.getX()
                && left.getY() == right.getY()
                && left.getZ() == right.getZ();
    }

    /**
     * 沿指定方向取相对方块；距离必须为非负，0 返回原方块。
     */
    public static Block relative(Block block, BlockFace face, int distance) {
        Objects.requireNonNull(block, "block");
        Objects.requireNonNull(face, "face");
        if (distance < 0) {
            throw new IllegalArgumentException("distance must be >= 0");
        }
        return block.getRelative(face, distance);
    }
}
