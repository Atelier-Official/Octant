package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionRunner;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.ActionTarget;
import cc.wecraft.octant.api.action.StageHandler;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.internal.text.PlainTextService;
import cc.wecraft.octant.api.text.TextService;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 执行器实现：权限、冷却、能量、目标选择、状态机与取消。
 *
 * <p>所有入口都在主线程；若从异步线程调用，直接返回 NOT_READY，而不是偷偷
 * 切线程，避免调用方误以为已经执行。</p>
 */
public final class SimpleActionRunner implements ActionRunner {

    private final OctantScheduler scheduler;
    private final TextService text;
    private final Supplier<Optional<ActionEnergyProvider>> energyProvider;
    private final Map<String, StageHandler> customStages;
    private final RequireGate requireGate;
    private final Supplier<ParticlePresetService> particlePresetService;
    private final Supplier<cc.wecraft.octant.api.animation.AnimationService> animationService;
    private final TargetResolver targetResolver = new TargetResolver();
    private final Map<UUID, Map<String, Long>> cooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, List<ActionExecution>> active = new ConcurrentHashMap<>();

    public SimpleActionRunner(OctantScheduler scheduler, TextService text) {
        this(scheduler, text, Optional::empty);
    }

    public SimpleActionRunner(
            OctantScheduler scheduler,
            TextService text,
            Supplier<Optional<ActionEnergyProvider>> energyProvider) {
        this(scheduler, text, energyProvider, Map.of());
    }

    /**
     * @param customStages 下游注册的阶段处理器；与注册服务共用同一个 Map 实例，
     *                     注册后新执行立刻可见
     */
    public SimpleActionRunner(
            OctantScheduler scheduler,
            TextService text,
            Supplier<Optional<ActionEnergyProvider>> energyProvider,
            Map<String, StageHandler> customStages) {
        this(scheduler, text, energyProvider, customStages, null);
    }

    /**
     * @param requireGate {@code require}/{@code condition}/{@code set-var} 脚本阶段网关；
     *                    {@code null} 时含脚本阶段的技能视为不可运行
     */
    public SimpleActionRunner(
            OctantScheduler scheduler,
            TextService text,
            Supplier<Optional<ActionEnergyProvider>> energyProvider,
            Map<String, StageHandler> customStages,
            RequireGate requireGate) {
        this(scheduler, text, energyProvider, customStages, requireGate, () -> null);
    }

    /**
     * @param particlePresetService 可选的粒子预设库提供者；每次执行 stage 时按需查找，
     *                              animation 模块关闭/启用都能安全返回 {@code null}
     */
    public SimpleActionRunner(
            OctantScheduler scheduler,
            TextService text,
            Supplier<Optional<ActionEnergyProvider>> energyProvider,
            Map<String, StageHandler> customStages,
            RequireGate requireGate,
            Supplier<ParticlePresetService> particlePresetService) {
        this(scheduler, text, energyProvider, customStages, requireGate, particlePresetService, () -> null);
    }

    /**
     * @param animationService 可选的时间线服务提供者；timeline 阶段按需解析，
     *                         animation 模块关闭时返回 {@code null} 并让阶段失败
     */
    public SimpleActionRunner(
            OctantScheduler scheduler,
            TextService text,
            Supplier<Optional<ActionEnergyProvider>> energyProvider,
            Map<String, StageHandler> customStages,
            RequireGate requireGate,
            Supplier<ParticlePresetService> particlePresetService,
            Supplier<cc.wecraft.octant.api.animation.AnimationService> animationService) {
        this.scheduler = scheduler;
        this.text = text == null ? new PlainTextService() : text;
        this.energyProvider = energyProvider == null ? Optional::empty : energyProvider;
        this.customStages = customStages == null ? Map.of() : customStages;
        this.requireGate = requireGate;
        this.particlePresetService = particlePresetService == null ? () -> null : particlePresetService;
        this.animationService = animationService == null ? () -> null : animationService;
    }

    @Override
    public ActionResult run(ActionContext context, ActionLine line) {
        if (!Bukkit.isPrimaryThread()) {
            return ActionResult.fail(ActionFailure.NOT_READY, "动作只能在主线程执行", List.of());
        }
        Player caster = Bukkit.getPlayer(context.casterId());
        if (caster == null || !caster.isOnline()) {
            return ActionResult.fail(ActionFailure.CANCELLED, "释放者不在线", List.of());
        }
        if (!context.worldName().isBlank()
                && !caster.getWorld().getName().equals(context.worldName())) {
            return ActionResult.fail(ActionFailure.CANCELLED, "释放者已切换世界", List.of());
        }
        if (!line.permission().isBlank() && !caster.hasPermission(line.permission())) {
            return ActionResult.fail(ActionFailure.PERMISSION,
                    "缺少权限 " + line.permission(), List.of());
        }

        ActionEnergyProvider provider = energyProvider.get().orElse(null);
        List<LivingEntity> targets = null;
        List<ActionStage> leadingRequires = leadingRequires(line.stages());
        if (!leadingRequires.isEmpty()) {
            targets = targetResolver.resolve(caster, context, line.target(), line.target().maxTargets());
            if (targets.isEmpty() && !line.target().allowEmpty()) {
                return ActionResult.fail(ActionFailure.TARGET_MISSING, "没有命中目标", List.of());
            }
            ActionResult blocked = precheckRequires(requireGate, leadingRequires, context, caster, targets, provider);
            if (blocked != null) {
                return blocked;
            }
        }

        long now = System.currentTimeMillis();
        long cooldownUntil = cooldowns
                .getOrDefault(caster.getUniqueId(), Map.of())
                .getOrDefault(line.id(), 0L);
        if (cooldownUntil > now) {
            long remain = (cooldownUntil - now + 49L) / 50L;
            return ActionResult.fail(ActionFailure.COOLDOWN,
                    "冷却剩余 " + remain + " tick", List.of());
        }

        ActionEnergyProvider chargeProvider = null;
        int energyCost = 0;
        if (line.energy() > 0) {
            if (context.variables().containsKey("energy")) {
                double available = variable(context.variables().get("energy"), 0.0D);
                if (available < line.energy()) {
                    return ActionResult.fail(ActionFailure.ENERGY,
                            "能量不足，需要 " + line.energy(), List.of());
                }
                energyCost = line.energy();
            } else if (provider != null) {
                double available = provider.available(caster.getUniqueId());
                if (available < line.energy()) {
                    return ActionResult.fail(ActionFailure.ENERGY,
                            "能量不足，需要 " + line.energy() + "，当前 " + available, List.of());
                }
                energyCost = line.energy();
                chargeProvider = provider;
            }
        }

        if (targets == null) {
            targets = targetResolver.resolve(caster, context, line.target(), line.target().maxTargets());
            if (targets.isEmpty() && !line.target().allowEmpty()) {
                return ActionResult.fail(ActionFailure.TARGET_MISSING, "没有命中目标", List.of());
            }
        }

        if (chargeProvider != null && !chargeProvider.consume(caster.getUniqueId(), line.energy())) {
            return ActionResult.fail(ActionFailure.ENERGY, "能量扣除失败", List.of());
        }

        if (line.cooldownTicks() > 0L) {
            cooldowns.computeIfAbsent(caster.getUniqueId(), ignored -> new ConcurrentHashMap<>())
                    .put(line.id(), now + line.cooldownTicks() * 50L);
        }

        ActionExecution execution = new ActionExecution(
                scheduler, text, targetResolver, customStages, line, context, caster, targets, energyCost,
                requireGate, provider, particlePresetService, animationService);
        active.computeIfAbsent(caster.getUniqueId(), ignored -> new ArrayList<>()).add(execution);
        ActionExecutionGuard.enter(caster.getUniqueId(), line.id());
        try {
            execution.start();
        } finally {
            ActionExecutionGuard.exit(caster.getUniqueId(), line.id());
        }
        cleanup(caster.getUniqueId());
        return execution.result();
    }

    @Override
    public int cancel(ActionContext context) {
        List<ActionExecution> executions = active.remove(context.casterId());
        if (executions == null) {
            return 0;
        }
        int count = 0;
        for (ActionExecution execution : executions) {
            if (!execution.isDone()) {
                execution.cancel();
                count++;
            }
        }
        return count;
    }

    static List<ActionStage> leadingRequires(List<ActionStage> stages) {
        List<ActionStage> result = new ArrayList<>();
        for (ActionStage stage : stages) {
            if ("require".equals(stage.type())) {
                result.add(stage);
            } else {
                break;
            }
        }
        return result;
    }

    /**
     * 前置 require 预检：在冷却判定、能量检查与扣除之前求值，条件不成立时
     * 直接返回 {@code REQUIREMENT_NOT_MET}，既不进入冷却也不扣能量。
     *
     * <p>预检发生在动作执行与 {@code set-var} 之前，只能看到
     * {@link ActionContext#variables()} 初始变量与角色/目标内置变量，看不到运行期
     * 局部变量的后续写回；需要读取运行期变量的 require 应写在赋值阶段之后。</p>
     */
    static ActionResult precheckRequires(
            RequireGate requireGate,
            List<ActionStage> stages,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        if (requireGate == null) {
            return ActionResult.fail(ActionFailure.STAGE_FAILED,
                    "阶段 require 失败：script 模块未启用", List.of("require unavailable"));
        }
        int index = 0;
        for (ActionStage stage : stages) {
            index++;
            String condition = stage.string("condition", "").trim();
            try {
                String reason = requireGate.failureReason(stage, context, caster, targets, provider);
                if (reason != null) {
                    return ActionResult.fail(ActionFailure.REQUIREMENT_NOT_MET, reason,
                            List.of("require blocked: " + condition));
                }
            } catch (RuntimeException error) {
                String detail = error instanceof ExpressionException expression
                        ? expression.format()
                        : error.getMessage();
                if (detail == null || detail.isBlank()) {
                    detail = error.getClass().getSimpleName();
                }
                return ActionResult.fail(ActionFailure.STAGE_FAILED,
                        "阶段 require 失败：" + detail,
                        List.of("stage#" + index + " require failed"));
            }
        }
        return null;
    }

    private void cleanup(UUID casterId) {
        List<ActionExecution> executions = active.get(casterId);
        if (executions == null) {
            return;
        }
        executions.removeIf(ActionExecution::isDone);
        if (executions.isEmpty()) {
            active.remove(casterId);
        }
    }

    private static double variable(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    /** 给探针使用的简单目标解析入口。 */
    public Optional<LivingEntity> firstTarget(ActionContext context, ActionTarget target) {
        Player caster = Bukkit.getPlayer(context.casterId());
        if (caster == null) {
            return Optional.empty();
        }
        List<LivingEntity> targets = targetResolver.resolve(caster, context, target, target.maxTargets());
        return targets.isEmpty() ? Optional.empty() : Optional.of(targets.get(0));
    }
}
