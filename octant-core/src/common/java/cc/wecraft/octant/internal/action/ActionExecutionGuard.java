package cc.wecraft.octant.internal.action;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 同步执行中的技能标记，用来阻断“技能伤害再次触发同一技能”的递归。
 *
 * <p>只覆盖当前主线程栈帧：伤害阶段同步触发的 {@code EntityDamageEvent}
 * 会看到标记；延迟阶段在后续 tick 执行，栈帧已退出，标记也会清除。这样
 * 不会永久封死某个技能，也不会把玩家正常攻击误判成技能伤害。</p>
 */
final class ActionExecutionGuard {

    private static final ThreadLocal<Map<UUID, Set<String>>> ACTIVE =
            ThreadLocal.withInitial(HashMap::new);

    private ActionExecutionGuard() {
    }

    static void enter(UUID casterId, String skillId) {
        ACTIVE.get()
                .computeIfAbsent(casterId, ignored -> new HashSet<>())
                .add(skillId);
    }

    static void exit(UUID casterId, String skillId) {
        Map<UUID, Set<String>> active = ACTIVE.get();
        Set<String> skills = active.get(casterId);
        if (skills == null) {
            return;
        }
        skills.remove(skillId);
        if (skills.isEmpty()) {
            active.remove(casterId);
        }
        if (active.isEmpty()) {
            ACTIVE.remove();
        }
    }

    static boolean active(UUID casterId, String skillId) {
        Set<String> skills = ACTIVE.get().get(casterId);
        return skills != null && skills.contains(skillId);
    }
}
