package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionValue;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * {@code require}/{@code condition}/{@code set-var} 阶段与 script 表达式引擎之间的桥。
 *
 * <p>同时实现编译期 {@link RequireCondition} 与运行期 {@link RequireGate}：
 * 引擎由 {@link Supplier} 延迟查找，因此 script 模块被关闭时 action 仍能正常
 * 启用，只是含脚本阶段的技能在编译阶段报 ACT014。</p>
 *
 * <p>变量注入规则：只注入当前引擎白名单内的名字；内置角色/目标变量优先于
 * {@link ActionContext#variables()} 与运行期局部变量同名键；{@code energy} 先取
 * 上下文/运行期变量，缺失时取 {@link ActionEnergyProvider#available(java.util.UUID)}；
 * 其余白名单变量（如 {@code combo} 与自定义变量）按“上下文初始值 &lt; 运行期
 * {@code set-var} 写回值”合并后透传，缺失时求值报 {@code SCRIPT_MISSING_VARIABLE}。
 * 无目标时目标变量取中性值（{@code target_exists=false}、{@code target_type=""}、
 * 数值为 0、{@code target_tags=[]}），不会因没有目标而报缺变量。</p>
 */
public final class ScriptRequireGate implements RequireCondition, RequireGate {

    private static final Set<String> BUILTIN = Set.of(
            "health", "max_health", "health_percent", "food", "level", "sneaking", "on_ground",
            "world", "trigger", "energy",
            "target_exists", "target_health", "target_max_health", "target_health_percent",
            "target_type", "target_tags");

    private final Supplier<ExpressionEngine> engines;

    public ScriptRequireGate(Supplier<ExpressionEngine> engines) {
        this.engines = engines == null ? () -> null : engines;
    }

    /** 供探针/诊断判断给定名字是否为只读内置变量。 */
    public static boolean isBuiltinVariable(String name) {
        return BUILTIN.contains(name);
    }

    @Override
    public boolean available() {
        return engine() != null;
    }

    @Override
    public String validate(String condition) {
        ExpressionEngine engine = engine();
        if (engine == null) {
            return "SCRIPT_DISABLED script 模块未启用";
        }
        try {
            engine.compile(condition);
            return null;
        } catch (ExpressionException error) {
            return error.format();
        }
    }

    @Override
    public String validateWriteTarget(String name) {
        ExpressionEngine engine = engine();
        if (engine == null) {
            return "SCRIPT_DISABLED script 模块未启用";
        }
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

    @Override
    public boolean writable(String name) {
        return validateWriteTarget(name) == null;
    }

    @Override
    public String failureReason(
            ActionStage stage,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        return failureReason(stage, context, Map.of(), caster, targets, provider);
    }

    @Override
    public String failureReason(
            ActionStage stage,
            ActionContext context,
            Map<String, Object> runtimeVariables,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        ExpressionEngine engine = engine();
        if (engine == null) {
            throw new IllegalStateException("script 模块未启用，无法执行 require 阶段");
        }
        String condition = stage.string("condition", "").trim();
        if (condition.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "require 阶段缺少 condition");
        }
        ExpressionContext variables = buildContext(
                engine.variables(), context, runtimeVariables, caster, targets, provider);
        if (engine.test(condition, variables)) {
            return null;
        }
        String message = stage.string("message", "").trim();
        return message.isEmpty() ? "条件不满足：" + condition : message;
    }

    @Override
    public ExpressionValue evaluate(
            String expression,
            ActionContext context,
            Map<String, Object> runtimeVariables,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        ExpressionEngine engine = engine();
        if (engine == null) {
            throw new IllegalStateException("script 模块未启用，无法求值表达式");
        }
        String source = expression == null ? "" : expression.trim();
        if (source.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "表达式不能为空");
        }
        ExpressionContext variables = buildContext(
                engine.variables(), context, runtimeVariables, caster, targets, provider);
        return engine.evaluate(source, variables);
    }

    /**
     * 构造表达式上下文（包内可见，供单测直接验证变量注入）。
     */
    static ExpressionContext buildContext(
            Set<String> whitelist,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        return buildContext(whitelist, context, Map.of(), caster, targets, provider);
    }

    /**
     * 构造表达式上下文，合并上下文初始变量与运行期局部变量。
     *
     * <p>优先级（高到低）：内置角色/目标/世界/触发变量 → {@code energy}（运行期/上下文，
     * 缺失回退 provider）→ 运行期 {@code set-var} 写回值 → 上下文初始变量。只注入白名单
     * 内名字；{@code context} 与 {@code runtimeVariables} 都不会被修改。</p>
     */
    static ExpressionContext buildContext(
            Set<String> whitelist,
            ActionContext context,
            Map<String, Object> runtimeVariables,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        Set<String> allowed = whitelist == null ? Set.of() : whitelist;
        Map<String, Object> values = new LinkedHashMap<>();
        double casterMax = maxHealth(caster);
        double casterHealth = caster.getHealth();
        putIf(values, allowed, "health", casterHealth);
        putIf(values, allowed, "max_health", casterMax);
        putIf(values, allowed, "health_percent", casterMax <= 0.0D ? 0.0D : casterHealth / casterMax);
        putIf(values, allowed, "food", caster.getFoodLevel());
        putIf(values, allowed, "level", caster.getLevel());
        putIf(values, allowed, "sneaking", caster.isSneaking());
        putIf(values, allowed, "on_ground", caster.isOnGround());
        putIf(values, allowed, "world", caster.getWorld().getName());
        putIf(values, allowed, "trigger", context.trigger());

        LivingEntity target = targets == null || targets.isEmpty() ? null : targets.get(0);
        putIf(values, allowed, "target_exists", target != null);
        if (target == null) {
            putIf(values, allowed, "target_health", 0.0D);
            putIf(values, allowed, "target_max_health", 0.0D);
            putIf(values, allowed, "target_health_percent", 0.0D);
            putIf(values, allowed, "target_type", "");
            putIf(values, allowed, "target_tags", List.of());
        } else {
            double targetMax = maxHealth(target);
            double targetHealth = target.getHealth();
            putIf(values, allowed, "target_health", targetHealth);
            putIf(values, allowed, "target_max_health", targetMax);
            putIf(values, allowed, "target_health_percent", targetMax <= 0.0D ? 0.0D : targetHealth / targetMax);
            putIf(values, allowed, "target_type", typeKey(target));
            putIf(values, allowed, "target_tags", new ArrayList<>(target.getScoreboardTags()));
        }

        Map<String, Object> provided = new LinkedHashMap<>(context.variables());
        if (runtimeVariables != null) {
            for (Map.Entry<String, Object> entry : runtimeVariables.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    provided.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (allowed.contains("energy")) {
            Object energy = provided.get("energy");
            if (energy != null) {
                values.put("energy", energy);
            } else if (provider != null) {
                values.put("energy", provider.available(caster.getUniqueId()));
            }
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

    private static void putIf(Map<String, Object> values, Set<String> allowed, String name, Object value) {
        if (allowed.contains(name) && value != null) {
            values.put(name, value);
        }
    }

    private static String typeKey(LivingEntity entity) {
        EntityType type = entity.getType();
        if (type == null) {
            return "";
        }
        NamespacedKey key = type.getKey();
        String raw = key == null ? type.name() : key.getKey();
        return raw.toLowerCase(Locale.ROOT);
    }

    private static double maxHealth(LivingEntity entity) {
        AttributeInstance attribute;
        try {
            attribute = entity.getAttribute(Attribute.MAX_HEALTH);
        } catch (LinkageError | RuntimeException ignored) {
            // 离线纯 JVM 单测没有 Bukkit 属性注册表，读取 Attribute 常量会失败；
            // 此时退回原版默认上限 20，真实服务端始终能取到属性实例。
            return 20.0D;
        }
        if (attribute == null) {
            return 20.0D;
        }
        double value = attribute.getValue();
        return Double.isFinite(value) && value > 0.0D ? value : 20.0D;
    }

    private ExpressionEngine engine() {
        return engines.get();
    }
}
