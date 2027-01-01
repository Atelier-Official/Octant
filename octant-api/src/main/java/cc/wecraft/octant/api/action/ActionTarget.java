package cc.wecraft.octant.api.action;

/**
 * 编译后的目标选择描述。
 *
 * @param type        self / nearby / ray / area / party / marker，或下游注册的扩展类型
 * @param range       距离上限，单位方块
 * @param radius      区域半径，仅 area 使用
 * @param maxTargets  命中上限，0 表示使用模块默认值
 * @param throughWall 射线是否忽略方块遮挡
 * @param allowEmpty  没有目标时是否仍继续执行管线
 * @param center      中心策略：caster / ray-hit / target
 */
public record ActionTarget(
        String type,
        double range,
        double radius,
        int maxTargets,
        boolean throughWall,
        boolean allowEmpty,
        String center
) {

    public ActionTarget {
        type = type == null || type.isBlank() ? "self" : type.trim().toLowerCase();
        range = range <= 0.0D ? 8.0D : range;
        radius = radius <= 0.0D ? 3.0D : radius;
        maxTargets = maxTargets <= 0 ? 16 : maxTargets;
        center = center == null || center.isBlank() ? "caster" : center.trim().toLowerCase();
    }

    /** 默认自身目标。 */
    public static ActionTarget self() {
        return new ActionTarget("self", 8.0D, 3.0D, 1, false, true, "caster");
    }
}
