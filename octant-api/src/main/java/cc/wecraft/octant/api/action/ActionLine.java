package cc.wecraft.octant.api.action;

import java.util.List;
import java.util.Objects;

/**
 * 编译完成、可直接交给执行器的技能。
 *
 * @param id                  完整技能 id，例如 {@code pyromancer/ember-burst}
 * @param namespace           命名空间，例如 {@code veyra}
 * @param source              来源描述，通常是配置文件路径
 * @param triggerType         触发器类型，例如 {@code right-click}
 * @param triggerItem         可选触发物品键，空字符串表示不限制
 * @param triggerSneak        是否要求潜行状态
 * @param triggerIntervalTicks 定时触发器周期，0 表示非定时
 * @param cooldownTicks       冷却 tick 数
 * @param energy              能量消耗
 * @param permission          权限节点，空字符串表示不限制
 * @param target              目标选择描述
 * @param stages              根管线
 * @param stageCount          含嵌套阶段的总数
 */
public record ActionLine(
        String id,
        String namespace,
        String source,
        String triggerType,
        String triggerItem,
        boolean triggerSneak,
        long triggerIntervalTicks,
        long cooldownTicks,
        int energy,
        String permission,
        ActionTarget target,
        List<ActionStage> stages,
        int stageCount
) {

    public ActionLine {
        Objects.requireNonNull(id, "id");
        id = id.trim();
        namespace = namespace == null ? "" : namespace.trim();
        source = source == null ? "" : source;
        triggerType = triggerType == null || triggerType.isBlank() ? "none" : triggerType.trim().toLowerCase();
        triggerItem = triggerItem == null ? "" : triggerItem.trim();
        triggerIntervalTicks = Math.max(0L, triggerIntervalTicks);
        cooldownTicks = Math.max(0L, cooldownTicks);
        energy = Math.max(0, energy);
        permission = permission == null ? "" : permission.trim();
        target = target == null ? ActionTarget.self() : target;
        stages = List.copyOf(stages == null ? List.of() : stages);
        stageCount = Math.max(0, stageCount);
    }

    /** 技能是否由定时器驱动。 */
    public boolean timed() {
        return "timer".equals(triggerType) && triggerIntervalTicks > 0L;
    }
}
