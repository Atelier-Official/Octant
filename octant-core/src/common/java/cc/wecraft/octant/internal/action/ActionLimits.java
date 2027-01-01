package cc.wecraft.octant.internal.action;

/**
 * action.yml 中的编译与运行时上限。
 *
 * @param maxStages  单技能含嵌套阶段总数
 * @param maxDepth   嵌套深度
 * @param maxTargets 单次目标上限
 * @param maxLoops   单次释放允许的最大重复次数
 */
public record ActionLimits(int maxStages, int maxDepth, int maxTargets, int maxLoops) {

    public ActionLimits {
        maxStages = maxStages <= 0 ? 64 : Math.min(maxStages, 512);
        maxDepth = maxDepth <= 0 ? 8 : Math.min(maxDepth, 32);
        maxTargets = maxTargets <= 0 ? 16 : Math.min(maxTargets, 256);
        maxLoops = maxLoops <= 0 ? 20 : Math.min(maxLoops, 200);
    }

    public static ActionLimits defaults() {
        return new ActionLimits(64, 8, 16, 20);
    }
}
