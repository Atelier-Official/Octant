package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.Vector;

import java.util.Objects;

/**
 * 方向向量小工具。
 *
 * <p>技能里最常写错的不是形状判定，而是“方向从哪来”：从朝向取前向、把视线压平、
 * 绕着 Y 轴转一圈做扇形、把长度夹到合理范围。这些都不需要世界数据，本类全部是
 * 纯计算，不读写方块、不查实体。</p>
 *
 * <p>零向量一律安全：{@link #of}、{@link #flat} 在长度为 0 时返回零向量而不是抛异常，
 * {@link #angle} 遇到零向量返回 0，{@link #yaw}/{@link #pitch} 也返回 0。返回的
 * {@link Vector} 都是新实例，调用方随便改，不会污染内部状态。</p>
 */
public final class Vectors {

    private static final double EPSILON = 1.0E-9D;

    private Vectors() {
    }

    /**
     * 从 {@code from} 指向 {@code to} 的单位向量；两点重合或跨世界返回零向量。
     */
    public static Vector of(Location from, Location to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!sameWorld(from, to)) {
            return new Vector();
        }
        return normalize(new Vector(
                to.getX() - from.getX(),
                to.getY() - from.getY(),
                to.getZ() - from.getZ()));
    }

    /**
     * 位置朝向对应的单位前向，等价于 {@link Location#getDirection()}。
     */
    public static Vector forward(Location location) {
        Objects.requireNonNull(location, "location");
        return normalize(location.getDirection());
    }

    /**
     * 压平到水平面并归一化；本来就竖直的向量返回零向量。
     */
    public static Vector flat(Vector vector) {
        Objects.requireNonNull(vector, "vector");
        return normalize(new Vector(vector.getX(), 0.0D, vector.getZ()));
    }

    /**
     * 绕 Y 轴旋转指定角度（度）；角度非有限时返回原向量副本。
     */
    public static Vector rotateY(Vector vector, double degrees) {
        Objects.requireNonNull(vector, "vector");
        if (!Double.isFinite(degrees)) {
            return vector.clone();
        }
        return vector.clone().rotateAroundY(Math.toRadians(degrees));
    }

    /**
     * 两个向量的夹角（度，0..180）；任一为零向量返回 0。
     */
    public static double angle(Vector first, Vector second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        double product = first.lengthSquared() * second.lengthSquared();
        if (product < EPSILON * EPSILON) {
            return 0.0D;
        }
        double cosine = first.dot(second) / Math.sqrt(product);
        return Math.toDegrees(Math.acos(Math.max(-1.0D, Math.min(1.0D, cosine))));
    }

    /**
     * 线性插值，{@code t} 夹到 {@code 0..1}；非有限 {@code t} 按 0 处理。
     */
    public static Vector lerp(Vector from, Vector to, double t) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        double ratio = Double.isFinite(t) ? Math.max(0.0D, Math.min(1.0D, t)) : 0.0D;
        return new Vector(
                from.getX() + (to.getX() - from.getX()) * ratio,
                from.getY() + (to.getY() - from.getY()) * ratio,
                from.getZ() + (to.getZ() - from.getZ()) * ratio);
    }

    /**
     * 把长度夹到 {@code maxLength} 以内；上限非有限或 {@code <= 0} 返回零向量。
     */
    public static Vector clamp(Vector vector, double maxLength) {
        Objects.requireNonNull(vector, "vector");
        if (!Double.isFinite(maxLength) || maxLength <= 0.0D) {
            return new Vector();
        }
        double length = vector.length();
        if (length <= maxLength || length < EPSILON) {
            return vector.clone();
        }
        return vector.clone().multiply(maxLength / length);
    }

    /**
     * 从位置沿方向位移；保留原位置的 yaw/pitch，距离非有限时不移动。
     */
    public static Location offset(Location location, Vector direction, double distance) {
        Objects.requireNonNull(location, "location");
        Objects.requireNonNull(direction, "direction");
        Location result = location.clone();
        if (!Double.isFinite(distance) || distance == 0.0D) {
            return result;
        }
        result.add(direction.clone().multiply(distance));
        return result;
    }

    /**
     * 向量对应的 Minecraft yaw（度，-180..180）；零向量返回 0。
     */
    public static double yaw(Vector vector) {
        Objects.requireNonNull(vector, "vector");
        if (vector.lengthSquared() < EPSILON) {
            return 0.0D;
        }
        return Math.toDegrees(Math.atan2(-vector.getX(), vector.getZ()));
    }

    /**
     * 向量对应的 Minecraft pitch（度，-90..90）；零向量返回 0。
     */
    public static double pitch(Vector vector) {
        Objects.requireNonNull(vector, "vector");
        double horizontal = Math.sqrt(vector.getX() * vector.getX() + vector.getZ() * vector.getZ());
        if (horizontal < EPSILON && Math.abs(vector.getY()) < EPSILON) {
            return 0.0D;
        }
        return Math.toDegrees(Math.atan2(-vector.getY(), horizontal));
    }

    private static Vector normalize(Vector vector) {
        if (vector.lengthSquared() < EPSILON) {
            return new Vector();
        }
        return vector.normalize();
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
