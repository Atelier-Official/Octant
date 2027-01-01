package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 实体范围与存活状态小工具。
 *
 * <p>面向技能目标选择、区域效果和实体状态展示：统一球形范围查询、存活判断与
 * 血量比例计算。所有方法只读，不修改实体状态，也不替调用方切线程。</p>
 *
 * <p>范围查询先用世界实体包围盒粗筛，再按 {@link Locations#within} 做球形距离
 * 过滤；结果按服务端实体顺序排列且不可变。大半径高频调用会扫描世界实体，调用方
 * 应避免每 tick 全服扫描。</p>
 */
public final class Entities {

    private Entities() {
    }

    /**
     * 查找球形半径内的实体。
     *
     * <p>位置为空、世界未加载、半径非有限或为负时返回空列表；谓词为空抛
     * {@link NullPointerException}。谓词不得修改实体状态。</p>
     */
    public static List<Entity> nearby(Location center, double radius, Predicate<Entity> filter) {
        Objects.requireNonNull(filter, "filter");
        if (center == null || center.getWorld() == null
                || !Double.isFinite(radius) || radius < 0.0D) {
            return List.of();
        }
        return center.getWorld()
                .getNearbyEntities(center, radius, radius, radius)
                .stream()
                .filter(entity -> Locations.within(center, entity.getLocation(), radius))
                .filter(filter)
                .toList();
    }

    /**
     * 查找球形半径内指定类型的实体，结果不可变。
     */
    public static <T extends Entity> List<T> nearby(Location center, double radius, Class<T> type) {
        Objects.requireNonNull(type, "type");
        return cast(nearby(center, radius, type::isInstance), type);
    }

    /**
     * 查找球形半径内指定类型、再按谓词筛选的实体，结果不可变。
     */
    public static <T extends Entity> List<T> nearby(Location center, double radius,
                                                    Class<T> type, Predicate<T> filter) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(filter, "filter");
        return cast(nearby(center, radius,
                entity -> type.isInstance(entity) && filter.test(type.cast(entity))), type);
    }

    /**
     * 实体是否在指定位置的球形半径内；实体或位置为空、跨世界返回 false。
     */
    public static boolean within(Entity entity, Location center, double radius) {
        return entity != null && Locations.within(entity.getLocation(), center, radius);
    }

    /**
     * 实体是否有效且未死亡；所有实体统一检查 {@code isValid() && !isDead()}。
     */
    public static boolean isAlive(Entity entity) {
        return entity != null && entity.isValid() && !entity.isDead();
    }

    /**
     * 是否为玩家实体。
     */
    public static boolean isPlayer(Entity entity) {
        return entity instanceof Player;
    }

    /**
     * 当前血量；空实体返回 0，不抛异常。
     */
    public static double health(LivingEntity entity) {
        return entity == null ? 0.0D : Math.max(0.0D, entity.getHealth());
    }

    /**
     * 最大血量；空实体或缺少最大血量属性返回 0。
     */
    public static double maxHealth(LivingEntity entity) {
        if (entity == null) {
            return 0.0D;
        }
        AttributeInstance attribute = entity.getAttribute(Attribute.MAX_HEALTH);
        return attribute == null ? 0.0D : Math.max(0.0D, attribute.getValue());
    }

    /**
     * 血量比例，范围 0..1；最大血量为 0 时返回 0。
     */
    public static double healthPercent(LivingEntity entity) {
        double max = maxHealth(entity);
        if (max <= 0.0D) {
            return 0.0D;
        }
        return Numbers.clamp(health(entity) / max, 0.0D, 1.0D);
    }

    private static <T extends Entity> List<T> cast(List<Entity> entities, Class<T> type) {
        return entities.stream().map(type::cast).toList();
    }
}
