package cc.wecraft.octant.api.util;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 视线与射线检测的小工具。
 *
 * <p>技能是否“穿墙命中”、粒子是否“被地形挡住”、传送落点是否被方块占据，最终都落到
 * 同一条直线上：从起点沿方向走多远会遇到第一个方块。本类封装
 * {@link World#rayTraceBlocks(Location, Vector, double, FluidCollisionMode, boolean)}，
 * 只读不改世界。</p>
 *
 * <p>默认的 {@link #canSee(Location, Location)} 把液体视为透明、可穿过方块（草、火把等）
 * 视为不遮挡，这与玩家“能不能看到”的直觉一致；需要严格判定时传
 * {@code ignorePassable=false} 并改用 {@link #canSee(Location, Location, boolean)}。
 * 这些方法读取世界方块数据，必须在主线程调用。</p>
 */
public final class Sight {

    private static final double EPSILON = 1.0E-6D;

    private Sight() {
    }

    /**
     * 沿方向投射一条射线，返回原始命中结果。
     *
     * <p>起点或方向为空、距离非有限或 {@code <= 0}、方向为零向量、位置没有世界时
     * 返回空。液体不遮挡，可穿过方块不遮挡。</p>
     */
    public static Optional<RayTraceResult> trace(Location from, Vector direction, double maxDistance) {
        return trace(from, direction, maxDistance, FluidCollisionMode.NEVER, true);
    }

    /**
     * 沿方向投射一条射线，可指定液体碰撞模式与是否忽略可穿过方块。
     */
    public static Optional<RayTraceResult> trace(Location from, Vector direction, double maxDistance,
                                                 FluidCollisionMode mode, boolean ignorePassable) {
        Objects.requireNonNull(mode, "mode");
        if (from == null || direction == null || from.getWorld() == null
                || !Double.isFinite(maxDistance) || maxDistance <= 0.0D
                || direction.lengthSquared() < EPSILON) {
            return Optional.empty();
        }
        World world = from.getWorld();
        Vector unit = direction.clone().normalize();
        return Optional.ofNullable(world.rayTraceBlocks(from, unit, maxDistance, mode, ignorePassable));
    }

    /**
     * 沿方向第一个命中的方块位置，保留起点的 yaw/pitch。
     */
    public static Optional<Location> firstBlock(Location from, Vector direction, double maxDistance) {
        return trace(from, direction, maxDistance)
                .map(hit -> at(from, hit.getHitPosition()));
    }

    /**
     * 从 {@code from} 看向 {@code to} 时第一个命中的方块位置；跨世界返回空。
     */
    public static Optional<Location> firstBlock(Location from, Location to) {
        if (from == null || to == null || !sameWorld(from, to)) {
            return Optional.empty();
        }
        Vector delta = to.toVector().subtract(from.toVector());
        return firstBlock(from, delta, delta.length());
    }

    /**
     * 两点之间是否没有方块遮挡；跨世界、缺世界一律返回 false。
     */
    public static boolean canSee(Location from, Location to) {
        return canSee(from, to, true);
    }

    /**
     * 两点之间是否没有方块遮挡；{@code ignorePassable} 为 false 时草、火把也算遮挡。
     */
    public static boolean canSee(Location from, Location to, boolean ignorePassable) {
        if (from == null || to == null || !sameWorld(from, to)) {
            return false;
        }
        Vector delta = to.toVector().subtract(from.toVector());
        double length = delta.length();
        if (length < EPSILON) {
            return true;
        }
        RayTraceResult hit = from.getWorld().rayTraceBlocks(from, delta.clone().multiply(1.0D / length),
                length, FluidCollisionMode.NEVER, ignorePassable);
        if (hit == null) {
            return true;
        }
        return hit.getHitPosition().distance(from.toVector()) >= length - EPSILON;
    }

    /**
     * {@link #canSee(Location, Location)} 的取反，便于直接作为“被遮挡”判断。
     */
    public static boolean isBlocked(Location from, Location to) {
        return !canSee(from, to);
    }

    /**
     * 沿方向第一个命中的实体（不限定生物）。
     *
     * <p>射线只考虑实体碰撞箱，不做方块遮挡；要判“能不能打到”请再叠一次
     * {@link #canSee(Location, Location)}。起点或方向为空、距离非有限或
     * {@code <= 0}、方向为零向量时返回空。</p>
     */
    public static Optional<Entity> firstEntity(Location from, Vector direction, double maxDistance) {
        return firstEntity(from, direction, maxDistance, 0.0D, entity -> true);
    }

    /**
     * 沿方向第一个命中的实体，可指定碰撞箱外扩半径与实体谓词。
     *
     * <p>{@code raySize} 为 0 表示按真实碰撞箱判定；放大到 0.5 左右会让“贴边擦过”
     * 也判命中，适合手感宽松的技能。谓词为 null 抛 {@code NullPointerException}。</p>
     */
    public static Optional<Entity> firstEntity(Location from, Vector direction, double maxDistance,
                                               double raySize, Predicate<Entity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (from == null || direction == null || from.getWorld() == null
                || !Double.isFinite(maxDistance) || maxDistance <= 0.0D
                || !Double.isFinite(raySize) || raySize < 0.0D
                || direction.lengthSquared() < EPSILON) {
            return Optional.empty();
        }
        Vector unit = direction.clone().normalize();
        RayTraceResult hit = from.getWorld().rayTraceEntities(from, unit, maxDistance, raySize, filter);
        if (hit == null || hit.getHitEntity() == null) {
            return Optional.empty();
        }
        return Optional.of(hit.getHitEntity());
    }

    /**
     * 从 {@code from} 看向 {@code to} 时第一个命中的实体；跨世界返回空。
     */
    public static Optional<Entity> firstEntity(Location from, Location to) {
        return firstEntity(from, to, entity -> true);
    }

    /**
     * 从 {@code from} 看向 {@code to} 时第一个命中的实体，可带谓词。
     */
    public static Optional<Entity> firstEntity(Location from, Location to, Predicate<Entity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (from == null || to == null || !sameWorld(from, to)) {
            return Optional.empty();
        }
        Vector delta = to.toVector().subtract(from.toVector());
        return firstEntity(from, delta, delta.length(), 0.0D, filter);
    }

    private static Location at(Location template, Vector position) {
        Location result = template.clone();
        result.setX(position.getX());
        result.setY(position.getY());
        result.setZ(position.getZ());
        return result;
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
