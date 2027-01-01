package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.internal.action.RequireCondition;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 离线编译期脚本校验钩子：复用运行时同一个 {@link SimpleExpressionEngine} 与
 * {@code modules/script.yml} 白名单，保证 lint 报出的 ACT014/ACT015/ACT016 与
 * 实机加载口径一致。
 */
final class OfflineScriptCondition implements RequireCondition {

    /** 与运行时 ScriptRequireGate.BUILTIN 一致：只读内置变量，不允许 set-var 写入。 */
    static final Set<String> BUILTIN = Set.of(
            "health", "max_health", "health_percent", "food", "level", "sneaking", "on_ground",
            "world", "trigger", "energy",
            "target_exists", "target_health", "target_max_health", "target_health_percent",
            "target_type", "target_tags");

    private final ExpressionEngine engine;

    OfflineScriptCondition(ScriptSettings settings) {
        this.engine = new SimpleExpressionEngine(
                settings.limits(), new LinkedHashSet<>(settings.whitelist()));
    }

    ExpressionEngine engine() {
        return engine;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String validate(String condition) {
        try {
            engine.compile(condition);
            return null;
        } catch (ExpressionException error) {
            return error.format();
        }
    }

    @Override
    public String validateWriteTarget(String name) {
        if (name == null || name.isBlank()) {
            return "SCRIPT_ARGUMENT 变量名不能为空";
        }
        String trimmed = name.trim();
        if (BUILTIN.contains(trimmed)) {
            return "SCRIPT_ARGUMENT 只读内置变量";
        }
        if (!engine.variables().contains(trimmed)) {
            return "SCRIPT_ARGUMENT 不在 modules/script.yml 的变量白名单（variables.whitelist）内";
        }
        return null;
    }
}
