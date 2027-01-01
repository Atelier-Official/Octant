package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * 粒子分发小工具。
 *
 * <p>只做两件事：在一个位置放粒子，或只给某个玩家放粒子。前者用于世界事件，
 * 后者用于“只有施法者看得见”的引导线、范围预览。带 {@code Particle} 类型但
 * 不引用任何具体常量，因此不受版本增删粒子名的影响。</p>
 *
 * <p>不做粒子上限、不做节流、不做动画曲线：这些属于表现层策略，
 * {@code Sanguis} 一类模块应自己按 tick 预算调度。参数非法（位置或粒子为空、
 * 数量为负、偏移或额外参数非有限值、玩家失效或跨世界）一律返回 false，
 * 不抛异常，方便直接放在技能触发链里。</p>
 */
public final class Particles {

    private Particles() {
    }

    /**
     * 在位置上放粒子，无偏移。
     */
    public static boolean spawn(Location location, Particle particle, int count) {
        return spawn(location, particle, count, 0.0D, 0.0D, 0.0D, 0.0D);
    }

    /**
     * 在位置上放粒子，指定三轴随机偏移，额外参数为 0。
     */
    public static boolean spawn(Location location, Particle particle, int count,
                                double offsetX, double offsetY, double offsetZ) {
        return spawn(location, particle, count, offsetX, offsetY, offsetZ, 0.0D);
    }

    /**
     * 在位置上放粒子；{@code extra} 是部分粒子的速度或数据参数，普通粒子传 0。
     */
    public static boolean spawn(Location location, Particle particle, int count,
                                double offsetX, double offsetY, double offsetZ, double extra) {
        if (location == null || particle == null || count < 0) {
            return false;
        }
        World world = location.getWorld();
        if (world == null
                || !Double.isFinite(offsetX) || !Double.isFinite(offsetY) || !Double.isFinite(offsetZ)
                || !Double.isFinite(extra)) {
            return false;
        }
        world.spawnParticle(particle, location, count, offsetX, offsetY, offsetZ, extra);
        return true;
    }

    /**
     * 只给指定玩家放粒子，无偏移；玩家失效或与位置不同世界返回 false。
     */
    public static boolean spawn(Player player, Location location, Particle particle, int count) {
        return spawn(player, location, particle, count, 0.0D, 0.0D, 0.0D, 0.0D);
    }

    /**
     * 只给指定玩家放粒子，指定偏移与额外参数。
     */
    public static boolean spawn(Player player, Location location, Particle particle, int count,
                                double offsetX, double offsetY, double offsetZ, double extra) {
        if (player == null || !player.isValid() || location == null || particle == null
                || count < 0) {
            return false;
        }
        World world = location.getWorld();
        if (world == null || !world.getUID().equals(player.getWorld().getUID())
                || !Double.isFinite(offsetX) || !Double.isFinite(offsetY) || !Double.isFinite(offsetZ)
                || !Double.isFinite(extra)) {
            return false;
        }
        player.spawnParticle(particle, location, count, offsetX, offsetY, offsetZ, extra);
        return true;
    }
}
