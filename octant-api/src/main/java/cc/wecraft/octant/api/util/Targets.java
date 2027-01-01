package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 按形状选目标的小工具。
 *
 * <p>{@link Shapes} 回答“这个点在不在范围内”，{@link Entities} 回答“附近有哪些
 * 实体”，本类把两者接起来：先用包围球粗筛，再用形状判定收窄。下游写技能时不必
 * 每次都手拼 {@code Entities.nearby(...).stream().filter(...)}。</p>
 *
 * <p>判定基于实体的 {@link Entity#getLocation()}（脚部原点），不做碰撞箱外扩；
 * 需要更宽松的命中请把半径或角度放大半格。默认不过滤死亡实体，需要时把
 * {@code Entities::isAlive} 作为谓词传入。</p>
 *
 * <p>所有方法只读、结果不可变；位置为空、跨世界、半径或角度非法时返回空列表，
 * 不抛异常。大范围查询仍会扫描世界实体列表，调用方应避免每 tick 全服扫描。</p>
 */
public final class Targets {

    private Targets() {
    }

    /**
     * 球形范围内的生物。
     */
    public static List<LivingEntity> sphere(Location center, double radius) {
        return sphere(center, radius, entity -> true);
    }

    /**
     * 球形范围内的生物，结果不可变。
     */
    public static List<LivingEntity> sphere(Location center, double radius,
                                            Predicate<LivingEntity> filter) {
        Objects.requireNonNull(filter, "filter");
        return Entities.nearby(center, radius, LivingEntity.class, filter);
    }

    /**
     * 圆锥范围内的生物；{@code direction} 只取方向，长度不影响结果。
     */
    public static List<LivingEntity> cone(Location origin, Location direction,
                                          double angleDegrees, double range) {
        return cone(origin, direction, angleDegrees, range, entity -> true);
    }

    /**
     * 圆锥范围内的生物，结果不可变。
     */
    public static List<LivingEntity> cone(Location origin, Location direction,
                                          double angleDegrees, double range,
                                          Predicate<LivingEntity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (origin == null || direction == null
                || !Double.isFinite(range) || range < 0.0D) {
            return List.of();
        }
        return Entities.nearby(origin, range, LivingEntity.class,
                entity -> filter.test(entity)
                        && Shapes.inCone(origin, direction, angleDegrees, range, entity.getLocation()));
    }

    /**
     * {@code from -> to} 胶囊体内（半径 {@code width}）的生物。
     */
    public static List<LivingEntity> line(Location from, Location to, double width) {
        return line(from, to, width, entity -> true);
    }

    /**
     * {@code from -> to} 胶囊体内的生物，结果不可变。
     */
    public static List<LivingEntity> line(Location from, Location to, double width,
                                          Predicate<LivingEntity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (from == null || to == null || from.getWorld() == null || to.getWorld() == null
                || !from.getWorld().getUID().equals(to.getWorld().getUID())
                || !Double.isFinite(width) || width < 0.0D) {
            return List.of();
        }
        double halfX = (to.getX() - from.getX()) / 2.0D;
        double halfY = (to.getY() - from.getY()) / 2.0D;
        double halfZ = (to.getZ() - from.getZ()) / 2.0D;
        double bounding = Math.sqrt(halfX * halfX + halfY * halfY + halfZ * halfZ) + width;
        Location midpoint = from.clone();
        midpoint.setX(from.getX() + halfX);
        midpoint.setY(from.getY() + halfY);
        midpoint.setZ(from.getZ() + halfZ);
        return Entities.nearby(midpoint, bounding, LivingEntity.class,
                entity -> filter.test(entity)
                        && Shapes.inLine(from, to, width, entity.getLocation()));
    }

    /**
     * 轴对齐盒内的生物；两个角点顺序无关。
     */
    public static List<LivingEntity> box(Location min, Location max) {
        return box(min, max, entity -> true);
    }

    /**
     * 轴对齐盒内的生物，结果不可变。
     */
    public static List<LivingEntity> box(Location min, Location max,
                                         Predicate<LivingEntity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (min == null || max == null || min.getWorld() == null || max.getWorld() == null
                || !min.getWorld().getUID().equals(max.getWorld().getUID())) {
            return List.of();
        }
        double halfX = (max.getX() - min.getX()) / 2.0D;
        double halfY = (max.getY() - min.getY()) / 2.0D;
        double halfZ = (max.getZ() - min.getZ()) / 2.0D;
        double bounding = Math.sqrt(halfX * halfX + halfY * halfY + halfZ * halfZ);
        Location midpoint = min.clone();
        midpoint.setX(min.getX() + halfX);
        midpoint.setY(min.getY() + halfY);
        midpoint.setZ(min.getZ() + halfZ);
        return Entities.nearby(midpoint, bounding, LivingEntity.class,
                entity -> filter.test(entity)
                        && Shapes.inBox(min, max, entity.getLocation()));
    }

    /**
     * 竖直圆柱内的生物；{@code base} 是底面圆心，高度沿 +Y。
     */
    public static List<LivingEntity> cylinder(Location base, double radius, double height) {
        return cylinder(base, radius, height, entity -> true);
    }

    /**
     * 竖直圆柱内的生物，结果不可变。
     */
    public static List<LivingEntity> cylinder(Location base, double radius, double height,
                                              Predicate<LivingEntity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (base == null || !Double.isFinite(radius) || radius < 0.0D
                || !Double.isFinite(height) || height < 0.0D) {
            return List.of();
        }
        double halfHeight = height / 2.0D;
        double bounding = Math.sqrt(radius * radius + halfHeight * halfHeight);
        Location center = base.clone();
        center.setY(base.getY() + halfHeight);
        return Entities.nearby(center, bounding, LivingEntity.class,
                entity -> filter.test(entity)
                        && Shapes.inCylinder(base, radius, height, entity.getLocation()));
    }

    /**
     * 中空竖直圆环内的生物；用于“圈外伤害、脚下安全”这类技能。
     */
    public static List<LivingEntity> ring(Location base, double innerRadius, double outerRadius,
                                          double height) {
        return ring(base, innerRadius, outerRadius, height, entity -> true);
    }

    /**
     * 中空竖直圆环内的生物，结果不可变。
     */
    public static List<LivingEntity> ring(Location base, double innerRadius, double outerRadius,
                                          double height, Predicate<LivingEntity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (base == null || !Double.isFinite(innerRadius) || innerRadius < 0.0D
                || !Double.isFinite(outerRadius) || outerRadius < 0.0D
                || innerRadius > outerRadius
                || !Double.isFinite(height) || height < 0.0D) {
            return List.of();
        }
        double halfHeight = height / 2.0D;
        double bounding = Math.sqrt(outerRadius * outerRadius + halfHeight * halfHeight);
        Location center = base.clone();
        center.setY(base.getY() + halfHeight);
        return Entities.nearby(center, bounding, LivingEntity.class,
                entity -> filter.test(entity)
                        && Shapes.inRing(base, innerRadius, outerRadius, height, entity.getLocation()));
    }

    /**
     * 球形范围内距离最近的一个生物。
     */
    public static Optional<LivingEntity> nearest(Location origin, double radius) {
        return nearest(origin, radius, entity -> true);
    }

    /**
     * 球形范围内距离最近的一个生物；没有命中返回空。
     */
    public static Optional<LivingEntity> nearest(Location origin, double radius,
                                                 Predicate<LivingEntity> filter) {
        return sphere(origin, radius, filter).stream()
                .min(Comparator.comparingDouble(
                        entity -> Locations.distanceSquared(origin, entity.getLocation())));
    }

    /**
     * 按到 {@code origin} 的距离升序排列；跨世界按正无穷处理，排在最后。
     */
    public static List<LivingEntity> sortedByDistance(Collection<? extends LivingEntity> targets,
                                                      Location origin) {
        Objects.requireNonNull(targets, "targets");
        Objects.requireNonNull(origin, "origin");
        List<LivingEntity> sorted = copy(targets);
        sorted.sort(Comparator.comparingDouble(
                entity -> Locations.distanceSquared(origin, entity.getLocation())));
        return List.copyOf(sorted);
    }

    /**
     * 只保留前 {@code max} 个；{@code max <= 0} 返回空列表。
     *
     * <p>不会自己排序，通常先 {@link #sortedByDistance} 再截断。</p>
     */
    public static List<LivingEntity> limit(Collection<? extends LivingEntity> targets, int max) {
        Objects.requireNonNull(targets, "targets");
        if (max <= 0) {
            return List.of();
        }
        List<LivingEntity> kept = new ArrayList<>(Math.min(max, targets.size()));
        for (LivingEntity target : targets) {
            if (target == null) {
                continue;
            }
            if (kept.size() >= max) {
                break;
            }
            kept.add(target);
        }
        return List.copyOf(kept);
    }

    /**
     * 排除指定实体（通常是被施法者自己）的谓词，可直接作为 filter 传入。
     */
    public static Predicate<LivingEntity> exclude(Entity... excluded) {
        if (excluded == null || excluded.length == 0) {
            return entity -> true;
        }
        Set<UUID> ids = new HashSet<>();
        for (Entity entity : excluded) {
            if (entity != null) {
                ids.add(entity.getUniqueId());
            }
        }
        if (ids.isEmpty()) {
            return entity -> true;
        }
        return entity -> entity != null && !ids.contains(entity.getUniqueId());
    }

    private static List<LivingEntity> copy(Collection<? extends LivingEntity> targets) {
        List<LivingEntity> copy = new ArrayList<>(targets.size());
        for (LivingEntity target : targets) {
            if (target != null) {
                copy.add(target);
            }
        }
        return copy;
    }
}
