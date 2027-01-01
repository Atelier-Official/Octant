package cc.wecraft.octant.api.util;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 技能范围形状的判定与采样。
 *
 * <p>全部基于 {@link Location} 的浮点坐标做纯计算，不读写方块、不生成实体，
 * 因此可以在主线程任意调用，也方便离线测试。六个判定覆盖常见的技能落点：
 * 方形（{@link #inBox}）、球形（{@link #inSphere}）、竖直圆柱
 * （{@link #inCylinder}）、竖直圆环（{@link #inRing}）、胶囊线段
 * （{@link #inLine}）与锥形（{@link #inCone}）。</p>
 *
 * <p>跨世界一律返回 false（采样返回空列表），不抛异常；null 参数按调用错误
 * 处理，抛 {@link NullPointerException}。半径、高度、宽度、角度等数值非有限
 * 或为负时返回 false。采样方法的点数上限为 4096，超过时抛
 * {@link IllegalArgumentException}，避免一次生成过多位置拖垮粒子渲染。</p>
 */
public final class Shapes {

    private static final int MAX_POINTS = 4096;
    private static final double EPSILON = 1.0E-9D;

    private Shapes() {
    }

    /**
     * 点是否在轴对齐盒内，边界算命中；{@code min} 与 {@code max} 谁大谁小都行。
     */
    public static boolean inBox(Location min, Location max, Location point) {
        Objects.requireNonNull(min, "min");
        Objects.requireNonNull(max, "max");
        Objects.requireNonNull(point, "point");
        if (!sameWorld(min, max) || !sameWorld(min, point)) {
            return false;
        }
        double lowX = Math.min(min.getX(), max.getX());
        double lowY = Math.min(min.getY(), max.getY());
        double lowZ = Math.min(min.getZ(), max.getZ());
        double highX = Math.max(min.getX(), max.getX());
        double highY = Math.max(min.getY(), max.getY());
        double highZ = Math.max(min.getZ(), max.getZ());
        return point.getX() >= lowX && point.getX() <= highX
                && point.getY() >= lowY && point.getY() <= highY
                && point.getZ() >= lowZ && point.getZ() <= highZ;
    }

    /**
     * 点是否在球内，边界算命中；半径为 0 时只命中球心。
     */
    public static boolean inSphere(Location center, double radius, Location point) {
        Objects.requireNonNull(center, "center");
        Objects.requireNonNull(point, "point");
        return Locations.within(center, point, radius);
    }

    /**
     * 点是否在竖直圆柱内：{@code base} 是底面圆心，高度沿 +Y 延伸。
     *
     * <p>水平距离按 X/Z 计算，Y 必须落在 {@code [base.y, base.y + height]}。</p>
     */
    public static boolean inCylinder(Location base, double radius, double height, Location point) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(point, "point");
        if (!Double.isFinite(radius) || radius < 0.0D
                || !Double.isFinite(height) || height < 0.0D) {
            return false;
        }
        if (!sameWorld(base, point)) {
            return false;
        }
        double deltaX = point.getX() - base.getX();
        double deltaZ = point.getZ() - base.getZ();
        if (deltaX * deltaX + deltaZ * deltaZ > radius * radius) {
            return false;
        }
        double deltaY = point.getY() - base.getY();
        return deltaY >= 0.0D && deltaY <= height;
    }

    /**
     * 点是否在竖直圆环内：内半径到外半径之间，高度沿 +Y 延伸。
     *
     * <p>内半径必须小于等于外半径，否则返回 false。做成中空环是为了让
     * “脚下安全区 + 外圈伤害”这类技能不必再单独排除圆心。</p>
     */
    public static boolean inRing(Location base, double innerRadius, double outerRadius,
                                 double height, Location point) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(point, "point");
        if (!Double.isFinite(innerRadius) || innerRadius < 0.0D
                || !Double.isFinite(outerRadius) || outerRadius < 0.0D
                || innerRadius > outerRadius
                || !Double.isFinite(height) || height < 0.0D) {
            return false;
        }
        if (!sameWorld(base, point)) {
            return false;
        }
        double deltaX = point.getX() - base.getX();
        double deltaZ = point.getZ() - base.getZ();
        double horizontal = deltaX * deltaX + deltaZ * deltaZ;
        if (horizontal < innerRadius * innerRadius || horizontal > outerRadius * outerRadius) {
            return false;
        }
        double deltaY = point.getY() - base.getY();
        return deltaY >= 0.0D && deltaY <= height;
    }

    /**
     * 点是否落在 {@code from -> to} 线段周围、半径 {@code width} 的胶囊体内。
     *
     * <p>{@code width} 是轨迹半径而不是直径；两端按半球收口。两点重合时
     * 退化为以该点为球心、{@code width} 为半径的球。</p>
     */
    public static boolean inLine(Location from, Location to, double width, Location point) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(point, "point");
        if (!Double.isFinite(width) || width < 0.0D) {
            return false;
        }
        if (!sameWorld(from, to) || !sameWorld(from, point)) {
            return false;
        }
        double axisX = to.getX() - from.getX();
        double axisY = to.getY() - from.getY();
        double axisZ = to.getZ() - from.getZ();
        double axisLengthSquared = axisX * axisX + axisY * axisY + axisZ * axisZ;
        double offsetX = point.getX() - from.getX();
        double offsetY = point.getY() - from.getY();
        double offsetZ = point.getZ() - from.getZ();
        double ratio = 0.0D;
        if (axisLengthSquared > EPSILON) {
            ratio = (offsetX * axisX + offsetY * axisY + offsetZ * axisZ) / axisLengthSquared;
            ratio = Math.min(1.0D, Math.max(0.0D, ratio));
        }
        double nearestX = from.getX() + axisX * ratio;
        double nearestY = from.getY() + axisY * ratio;
        double nearestZ = from.getZ() + axisZ * ratio;
        double deltaX = point.getX() - nearestX;
        double deltaY = point.getY() - nearestY;
        double deltaZ = point.getZ() - nearestZ;
        return deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ <= width * width;
    }

    /**
     * 点是否在以 {@code origin} 为顶点、指向 {@code direction} 的圆锥内。
     *
     * <p>{@code angleDegrees} 是半角，取值 {@code 0..180}；{@code range} 是母线
     * 长度。{@code direction} 与 {@code origin} 重合时形状无意义，返回 false。</p>
     */
    public static boolean inCone(Location origin, Location direction, double angleDegrees,
                                 double range, Location point) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(point, "point");
        if (!Double.isFinite(angleDegrees) || angleDegrees < 0.0D || angleDegrees > 180.0D
                || !Double.isFinite(range) || range < 0.0D) {
            return false;
        }
        if (!sameWorld(origin, direction) || !sameWorld(origin, point)) {
            return false;
        }
        double axisX = direction.getX() - origin.getX();
        double axisY = direction.getY() - origin.getY();
        double axisZ = direction.getZ() - origin.getZ();
        double axisLength = Math.sqrt(axisX * axisX + axisY * axisY + axisZ * axisZ);
        if (axisLength <= EPSILON) {
            return false;
        }
        double offsetX = point.getX() - origin.getX();
        double offsetY = point.getY() - origin.getY();
        double offsetZ = point.getZ() - origin.getZ();
        double offsetLength = Math.sqrt(offsetX * offsetX + offsetY * offsetY + offsetZ * offsetZ);
        if (offsetLength <= EPSILON) {
            return true;
        }
        if (offsetLength > range) {
            return false;
        }
        double cosine = (axisX * offsetX + axisY * offsetY + axisZ * offsetZ)
                / (axisLength * offsetLength);
        cosine = Math.min(1.0D, Math.max(-1.0D, cosine));
        return Math.toDegrees(Math.acos(cosine)) <= angleDegrees;
    }

    /**
     * 在 {@code from -> to} 之间按 {@code step} 等距采样，含起点与终点。
     *
     * <p>两点在同一位置时返回只含起点的单元素列表；跨世界返回空列表；
     * {@code step <= 0} 或点位数超过 4096 时抛 {@link IllegalArgumentException}。
     * 采样点保留起点的朝向（yaw/pitch）。</p>
     */
    public static List<Location> line(Location from, Location to, double step) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!Double.isFinite(step) || step <= 0.0D) {
            throw new IllegalArgumentException("step must be > 0");
        }
        if (!sameWorld(from, to)) {
            return List.of();
        }
        double deltaX = to.getX() - from.getX();
        double deltaY = to.getY() - from.getY();
        double deltaZ = to.getZ() - from.getZ();
        double distance = Math.sqrt(deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ);
        if (distance <= EPSILON) {
            return List.of(from.clone());
        }
        int steps = (int) Math.floor(distance / step);
        int total = steps + 2;
        if (total > MAX_POINTS) {
            throw new IllegalArgumentException("too many points: " + total + " > " + MAX_POINTS);
        }
        List<Location> points = new ArrayList<>(total);
        for (int index = 0; index <= steps; index++) {
            double ratio = Math.min(1.0D, (index * step) / distance);
            points.add(interpolate(from, to, ratio));
        }
        Location last = points.get(points.size() - 1);
        if (Math.abs(last.getX() - to.getX()) > EPSILON
                || Math.abs(last.getY() - to.getY()) > EPSILON
                || Math.abs(last.getZ() - to.getZ()) > EPSILON) {
            points.add(to.clone());
        }
        return List.copyOf(points);
    }

    /**
     * 在 {@code center} 所在的水平面上采样圆形轨迹，Y 保持不变。
     *
     * <p>点数必须不小于 3 且不超过 4096；半径非有限或为负时返回空列表。
     * 角度从 +X 轴开始逆时针均分，不重复首点。采样点保留中心点的朝向。</p>
     */
    public static List<Location> ring(Location center, double radius, int points) {
        Objects.requireNonNull(center, "center");
        if (!Double.isFinite(radius) || radius < 0.0D) {
            return List.of();
        }
        if (points < 3) {
            throw new IllegalArgumentException("points must be >= 3");
        }
        if (points > MAX_POINTS) {
            throw new IllegalArgumentException("too many points: " + points + " > " + MAX_POINTS);
        }
        List<Location> result = new ArrayList<>(points);
        for (int index = 0; index < points; index++) {
            double angle = (Math.PI * 2.0D * index) / points;
            Location sample = center.clone();
            sample.setX(center.getX() + Math.cos(angle) * radius);
            sample.setZ(center.getZ() + Math.sin(angle) * radius);
            result.add(sample);
        }
        return List.copyOf(result);
    }

    private static Location interpolate(Location from, Location to, double ratio) {
        Location result = from.clone();
        result.setX(from.getX() + (to.getX() - from.getX()) * ratio);
        result.setY(from.getY() + (to.getY() - from.getY()) * ratio);
        result.setZ(from.getZ() + (to.getZ() - from.getZ()) * ratio);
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
