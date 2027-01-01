package cc.wecraft.octant.cli.simulate;

import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.script.CompiledExpression;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionValue;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模拟执行用的脚本表达式网关：变量注入优先级与运行时
 * {@code ScriptRequireGate.buildContext} 保持一致（内置角色/目标变量优先，
 * energy 取运行期/上下文变量否则虚拟 provider 余额，其余白名单变量按
 * “上下文初始值 &lt; 运行期局部值”合并）。
 */
final class SimulationExpressions {

    private static final Set<String> BUILTIN = Set.of(
            "health", "max_health", "health_percent", "food", "level", "sneaking", "on_ground",
            "world", "trigger", "energy",
            "target_exists", "target_health", "target_max_health", "target_health_percent",
            "target_type", "target_tags");

    private final ExpressionEngine engine;
    private final Set<String> allowed;

    SimulationExpressions(ScriptSettings settings) {
        this.engine = new SimpleExpressionEngine(settings.limits(), new LinkedHashSet<>(settings.whitelist()));
        this.allowed = engine.variables();
    }

    boolean writable(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String trimmed = name.trim();
        return !BUILTIN.contains(trimmed) && allowed.contains(trimmed);
    }

    boolean test(String source, DummyEntity caster, List<DummyEntity> targets,
                 Map<String, Object> contextVariables, Map<String, Object> runtimeVariables,
                 double energyAvailable, String world, String trigger) {
        return engine.test(source, context(caster, targets, contextVariables, runtimeVariables,
                energyAvailable, world, trigger));
    }

    ExpressionValue evaluate(String source, DummyEntity caster, List<DummyEntity> targets,
                             Map<String, Object> contextVariables, Map<String, Object> runtimeVariables,
                             double energyAvailable, String world, String trigger) {
        String trimmed = source == null ? "" : source.trim();
        if (trimmed.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "表达式不能为空");
        }
        return engine.evaluate(trimmed, context(caster, targets, contextVariables, runtimeVariables,
                energyAvailable, world, trigger));
    }

    String failureReason(ActionStage stage, DummyEntity caster, List<DummyEntity> targets,
                         Map<String, Object> contextVariables, Map<String, Object> runtimeVariables,
                         double energyAvailable, String world, String trigger) {
        String condition = stage.string("condition", "").trim();
        if (condition.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "require 阶段缺少 condition");
        }
        if (test(condition, caster, targets, contextVariables, runtimeVariables, energyAvailable, world, trigger)) {
            return null;
        }
        String message = stage.string("message", "").trim();
        return message.isEmpty() ? "条件不满足：" + condition : message;
    }

    ExpressionContext context(DummyEntity caster, List<DummyEntity> targets,
                              Map<String, Object> contextVariables, Map<String, Object> runtimeVariables,
                              double energyAvailable, String world, String trigger) {
        Map<String, Object> values = new LinkedHashMap<>();
        putIf(values, "health", caster.health);
        putIf(values, "max_health", caster.maxHealth);
        putIf(values, "health_percent", caster.maxHealth <= 0.0D ? 0.0D : caster.health / caster.maxHealth);
        putIf(values, "food", caster.foodLevel);
        putIf(values, "level", caster.level);
        putIf(values, "sneaking", caster.sneaking);
        putIf(values, "on_ground", caster.onGround);
        putIf(values, "world", world);
        putIf(values, "trigger", trigger);

        DummyEntity target = targets == null || targets.isEmpty() ? null : targets.get(0);
        putIf(values, "target_exists", target != null);
        if (target == null) {
            putIf(values, "target_health", 0.0D);
            putIf(values, "target_max_health", 0.0D);
            putIf(values, "target_health_percent", 0.0D);
            putIf(values, "target_type", "");
            putIf(values, "target_tags", List.of());
        } else {
            putIf(values, "target_health", target.health);
            putIf(values, "target_max_health", target.maxHealth);
            putIf(values, "target_health_percent", target.maxHealth <= 0.0D ? 0.0D : target.health / target.maxHealth);
            putIf(values, "target_type", target.type);
            putIf(values, "target_tags", List.copyOf(target.tags));
        }

        Map<String, Object> provided = new LinkedHashMap<>();
        if (contextVariables != null) {
            provided.putAll(contextVariables);
        }
        if (runtimeVariables != null) {
            for (Map.Entry<String, Object> entry : runtimeVariables.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    provided.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (allowed.contains("energy")) {
            Object energy = provided.get("energy");
            values.put("energy", energy != null ? energy : energyAvailable);
        }
        for (Map.Entry<String, Object> entry : provided.entrySet()) {
            String key = entry.getKey();
            if (key == null || entry.getValue() == null) {
                continue;
            }
            if (allowed.contains(key) && !values.containsKey(key)) {
                values.put(key, entry.getValue());
            }
        }
        return ExpressionContext.of(values);
    }

    /** 供测试确认与运行时一致的编译检查口径。 */
    String validate(String source) {
        try {
            CompiledExpression ignored = engine.compile(source);
            return null;
        } catch (ExpressionException error) {
            return error.format();
        }
    }

    private void putIf(Map<String, Object> values, String name, Object value) {
        if (allowed.contains(name) && value != null) {
            values.put(name, value);
        }
    }
}
