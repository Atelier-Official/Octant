package cc.wecraft.octant.cli.simulate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一次模拟执行的输入契约：只描述虚拟目标与数值口径，不含任何 Bukkit 对象。
 *
 * <p>{@code energy} 是虚拟 {@code ActionEnergyProvider} 的可用池；
 * {@code variables} 对应 {@code ActionContext.variables()} 初始值，但不接受
 * {@code energy} 键（能量统一走 provider 池，避免与运行时特殊分支混淆）。</p>
 */
public record SimulationRequest(
        int targetCount,
        double energy,
        double casterHealth,
        double casterMaxHealth,
        double targetHealth,
        double targetMaxHealth,
        long seed,
        long maxTicks,
        Map<String, Object> variables,
        String trigger,
        String world,
        boolean permission,
        long cooldownRemaining,
        String targetType,
        List<String> animationIds,
        int animationStep
) {

    public static final int DEFAULT_TARGET_COUNT = 1;
    public static final double DEFAULT_ENERGY = 100.0D;
    public static final double DEFAULT_CASTER_HEALTH = 20.0D;
    public static final double DEFAULT_CASTER_MAX_HEALTH = 20.0D;
    public static final double DEFAULT_TARGET_HEALTH = 20.0D;
    public static final double DEFAULT_TARGET_MAX_HEALTH = 20.0D;
    public static final long DEFAULT_MAX_TICKS = 1200L;
    public static final long MAX_ALLOWED_TICKS = 72000L;

    public SimulationRequest {
        if (targetCount < 0 || targetCount > 256) {
            throw new IllegalArgumentException("targets 必须在 0..256，实际为 " + targetCount);
        }
        if (!Double.isFinite(energy) || energy < 0.0D) {
            throw new IllegalArgumentException("energy 必须是非负有限数字，实际为 " + energy);
        }
        if (!Double.isFinite(casterMaxHealth) || casterMaxHealth <= 0.0D) {
            throw new IllegalArgumentException("caster max-hp 必须是正数，实际为 " + casterMaxHealth);
        }
        if (!Double.isFinite(casterHealth) || casterHealth < 0.0D) {
            throw new IllegalArgumentException("caster hp 必须是非负数字，实际为 " + casterHealth);
        }
        if (!Double.isFinite(targetMaxHealth) || targetMaxHealth <= 0.0D) {
            throw new IllegalArgumentException("target max-hp 必须是正数，实际为 " + targetMaxHealth);
        }
        if (!Double.isFinite(targetHealth) || targetHealth < 0.0D) {
            throw new IllegalArgumentException("target hp 必须是非负数字，实际为 " + targetHealth);
        }
        if (maxTicks < 1L || maxTicks > MAX_ALLOWED_TICKS) {
            throw new IllegalArgumentException("max-ticks 必须在 1.." + MAX_ALLOWED_TICKS + "，实际为 " + maxTicks);
        }
        if (cooldownRemaining < 0L) {
            throw new IllegalArgumentException("cooldown-remaining 不能为负数，实际为 " + cooldownRemaining);
        }
        if (animationStep < 0) {
            throw new IllegalArgumentException("animation-step 不能为负数，实际为 " + animationStep);
        }
        Map<String, Object> vars = new LinkedHashMap<>();
        if (variables != null) {
            for (Map.Entry<String, Object> entry : variables.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("变量名不能为空");
                }
                if ("energy".equals(entry.getKey().trim())) {
                    throw new IllegalArgumentException("不支持通过 variables 传 energy；请使用 energy 参数控制虚拟能量池");
                }
                vars.put(entry.getKey().trim(), entry.getValue());
            }
        }
        variables = Collections.unmodifiableMap(vars);
        trigger = trigger == null || trigger.isBlank() ? "api" : trigger.trim();
        world = world == null || world.isBlank() ? "world" : world.trim();
        targetType = targetType == null || targetType.isBlank() ? "zombie" : targetType.trim().toLowerCase();
        List<String> ids = new ArrayList<>();
        if (animationIds != null) {
            for (String id : animationIds) {
                if (id != null && !id.isBlank()) {
                    ids.add(id.trim());
                }
            }
        }
        animationIds = List.copyOf(ids);
    }

    public static SimulationRequest defaults() {
        return new SimulationRequest(
                DEFAULT_TARGET_COUNT, DEFAULT_ENERGY,
                DEFAULT_CASTER_HEALTH, DEFAULT_CASTER_MAX_HEALTH,
                DEFAULT_TARGET_HEALTH, DEFAULT_TARGET_MAX_HEALTH,
                0L, DEFAULT_MAX_TICKS,
                Map.of(), "api", "world", true, 0L, "zombie",
                List.of(), 0);
    }

    public static SimulationRequest forTests(int targetCount, double energy, long seed, long maxTicks) {
        return new SimulationRequest(
                targetCount, energy,
                DEFAULT_CASTER_HEALTH, DEFAULT_CASTER_MAX_HEALTH,
                DEFAULT_TARGET_HEALTH, DEFAULT_TARGET_MAX_HEALTH,
                seed, maxTicks,
                Map.of(), "api", "world", true, 0L, "zombie",
                List.of(), 0);
    }

    public SimulationRequest withVariables(Map<String, Object> values) {
        return new SimulationRequest(
                targetCount, energy, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                seed, maxTicks, values == null ? Map.of() : values, trigger, world, permission,
                cooldownRemaining, targetType, animationIds, animationStep);
    }

    public SimulationRequest withTargets(int count) {
        return new SimulationRequest(
                count, energy, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                seed, maxTicks, variables, trigger, world, permission, cooldownRemaining,
                targetType, animationIds, animationStep);
    }

    public SimulationRequest withEnergy(double value) {
        return new SimulationRequest(
                targetCount, value, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                seed, maxTicks, variables, trigger, world, permission, cooldownRemaining,
                targetType, animationIds, animationStep);
    }

    public SimulationRequest withPermission(boolean allowed) {
        return new SimulationRequest(
                targetCount, energy, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                seed, maxTicks, variables, trigger, world, allowed, cooldownRemaining,
                targetType, animationIds, animationStep);
    }

    public SimulationRequest withCooldownRemaining(long ticks) {
        return new SimulationRequest(
                targetCount, energy, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                seed, maxTicks, variables, trigger, world, permission, ticks,
                targetType, animationIds, animationStep);
    }

    public SimulationRequest withAnimations(List<String> ids, int step) {
        return new SimulationRequest(
                targetCount, energy, casterHealth, casterMaxHealth, targetHealth, targetMaxHealth,
                seed, maxTicks, variables, trigger, world, permission, cooldownRemaining,
                targetType, Objects.requireNonNullElse(ids, List.of()), step);
    }
}
