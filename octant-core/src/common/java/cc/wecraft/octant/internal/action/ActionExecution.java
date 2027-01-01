package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.ActionTarget;
import cc.wecraft.octant.api.action.StageHandler;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationHandle;
import cc.wecraft.octant.api.animation.AnimationListener;
import cc.wecraft.octant.api.animation.AnimationService;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.ParticleParameter;
import cc.wecraft.octant.api.animation.ParticleParameterKind;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionValue;
import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 一次技能执行的运行时状态机。
 *
 * <p>同步阶段直接递归执行；delay/repeat 通过 {@link OctantScheduler} 续接，
 * 每条续接任务都登记在 {@link #tasks}，取消时统一撤掉。执行轨迹最多保留
 * 128 条，避免异常循环把内存打满。</p>
 */
final class ActionExecution {

    private static final int MAX_TRACE = 128;

    private final OctantScheduler scheduler;
    private final TextService text;
    private final TargetResolver targetResolver;
    private final Map<String, StageHandler> customStages;
    private final ActionLine line;
    private final ActionContext context;
    private final Player caster;
    private final int energyCost;
    private final List<LivingEntity> targets;
    private final RequireGate requireGate;
    private final ActionEnergyProvider energyProvider;
    private final java.util.function.Supplier<ParticlePresetService> particlePresetService;
    private final java.util.function.Supplier<AnimationService> animationService;
    private final ActionVariables variables;
    private final List<String> trace = new ArrayList<>();
    private final List<OctantTask> tasks = new ArrayList<>();
    private final List<AnimationHandle> timelines = new ArrayList<>();

    private boolean cancelled;
    private boolean completed;
    private boolean scheduled;
    private ActionFailure failure = ActionFailure.NONE;
    private String message = "";
    private int hits;
    private int stageIndex;

    ActionExecution(
            OctantScheduler scheduler,
            TextService text,
            TargetResolver targetResolver,
            Map<String, StageHandler> customStages,
            ActionLine line,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            int energyCost) {
        this(scheduler, text, targetResolver, customStages, line, context, caster, targets, energyCost, null, null);
    }

    ActionExecution(
            OctantScheduler scheduler,
            TextService text,
            TargetResolver targetResolver,
            Map<String, StageHandler> customStages,
            ActionLine line,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            int energyCost,
            RequireGate requireGate,
            ActionEnergyProvider energyProvider) {
        this(scheduler, text, targetResolver, customStages, line, context, caster, targets, energyCost,
                requireGate, energyProvider, () -> null);
    }

    ActionExecution(
            OctantScheduler scheduler,
            TextService text,
            TargetResolver targetResolver,
            Map<String, StageHandler> customStages,
            ActionLine line,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            int energyCost,
            RequireGate requireGate,
            ActionEnergyProvider energyProvider,
            java.util.function.Supplier<ParticlePresetService> particlePresetService) {
        this(scheduler, text, targetResolver, customStages, line, context, caster, targets, energyCost,
                requireGate, energyProvider, particlePresetService, () -> null);
    }

    ActionExecution(
            OctantScheduler scheduler,
            TextService text,
            TargetResolver targetResolver,
            Map<String, StageHandler> customStages,
            ActionLine line,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            int energyCost,
            RequireGate requireGate,
            ActionEnergyProvider energyProvider,
            java.util.function.Supplier<ParticlePresetService> particlePresetService,
            java.util.function.Supplier<AnimationService> animationService) {
        this.scheduler = scheduler;
        this.text = text;
        this.targetResolver = targetResolver;
        this.customStages = customStages == null ? Map.of() : customStages;
        this.line = line;
        this.context = context;
        this.caster = caster;
        this.energyCost = energyCost;
        this.targets = new ArrayList<>(targets);
        this.requireGate = requireGate;
        this.energyProvider = energyProvider;
        this.particlePresetService = particlePresetService == null ? () -> null : particlePresetService;
        this.animationService = animationService == null ? () -> null : animationService;
        this.variables = new ActionVariables(context.variables());
        this.hits = targets.size();
    }

    void start() {
        trace("targets=" + targets.size() + " trigger=" + context.trigger());
        runSequence(line.stages(), 0, this::finish);
    }

    void cancel() {
        if (completed || cancelled) {
            return;
        }
        cancelled = true;
        failure = ActionFailure.CANCELLED;
        message = "执行已取消";
        for (OctantTask task : tasks) {
            task.cancel();
        }
        tasks.clear();
        stopTimelines();
    }

    ActionResult result() {
        boolean success = failure == ActionFailure.NONE;
        return new ActionResult(success, failure, message, hits, energyCost, trace, scheduled);
    }

    boolean isDone() {
        return completed || cancelled;
    }

    private void runSequence(List<ActionStage> stages, int index, Runnable done) {
        if (cancelled) {
            return;
        }
        if (index >= stages.size()) {
            done.run();
            return;
        }
        ActionStage stage = stages.get(index);
        stageIndex++;
        try {
            execute(stage, () -> runSequence(stages, index + 1, done));
        } catch (Throwable throwable) {
            if (stage.continueOnError()) {
                trace("stage#" + stageIndex + " " + stage.type() + " failed (ignored): " + shortMessage(throwable));
                runSequence(stages, index + 1, done);
            } else {
                fail(ActionFailure.STAGE_FAILED,
                        "阶段 " + stage.type() + " 失败：" + shortMessage(throwable));
            }
        }
    }

    private void execute(ActionStage stage, Runnable next) {
        String type = stage.type();
        trace("stage#" + stageIndex + " " + type);
        switch (type) {
            case "damage" -> {
                damage(stage);
                next.run();
            }
            case "heal" -> {
                heal(stage);
                next.run();
            }
            case "potion" -> {
                potion(stage);
                next.run();
            }
            case "knockback" -> {
                knockback(stage);
                next.run();
            }
            case "particle" -> {
                particle(stage);
                next.run();
            }
            case "sound" -> {
                sound(stage);
                next.run();
            }
            case "message" -> {
                message(stage);
                next.run();
            }
            case "title" -> {
                title(stage);
                next.run();
            }
            case "actionbar" -> {
                actionbar(stage);
                next.run();
            }
            case "command" -> {
                command(stage);
                next.run();
            }
            case "give-item" -> {
                giveItem(stage);
                next.run();
            }
            case "take-item" -> {
                takeItem(stage);
                next.run();
            }
            case "teleport" -> {
                teleport(stage);
                next.run();
            }
            case "spawn-entity" -> {
                spawnEntity(stage);
                next.run();
            }
            case "projectile" -> {
                projectile(stage);
                next.run();
            }
            case "ray" -> {
                selectRay(stage);
                next.run();
            }
            case "area" -> {
                selectArea(stage);
                next.run();
            }
            case "delay" -> {
                long ticks = ActionTicks.parse(stage.parameters().get("duration"), 1L);
                if (ticks <= 0L) {
                    next.run();
                } else {
                    schedule(ticks, next);
                }
            }
            case "repeat" -> repeat(stage, next);
            case "probability" -> {
                double chance = stage.number("chance", 0.0D);
                if (ThreadLocalRandom.current().nextDouble() < chance) {
                    runSequence(stage.children(), 0, next);
                } else {
                    trace("probability skipped chance=" + chance);
                    next.run();
                }
            }
            case "require" -> requireStage(stage, next);
            case "condition" -> conditionStage(stage, next);
            case "set-var" -> setVarStage(stage, next);
            case "timeline" -> timelineStage(stage, next);
            default -> {
                StageHandler handler = customStages.get(type);
                if (handler == null) {
                    trace("unknown runtime stage " + type);
                    next.run();
                } else {
                    List<UUID> targetIds = new ArrayList<>(targets.size());
                    for (LivingEntity target : targets) {
                        targetIds.add(target.getUniqueId());
                    }
                    try {
                        handler.execute(stage, context, List.copyOf(targetIds));
                    } catch (RuntimeException runtime) {
                        throw runtime;
                    } catch (Exception checked) {
                        throw new IllegalStateException("自定义阶段 " + type + " 执行失败", checked);
                    }
                    trace("stage#" + stageIndex + " " + type + " custom");
                    next.run();
                }
            }
        }
    }

    private void damage(ActionStage stage) {
        double amount = stage.number("amount", 0.0D);
        for (LivingEntity target : targets) {
            target.damage(amount, caster);
        }
    }

    private void heal(ActionStage stage) {
        double amount = stage.number("amount", 0.0D);
        for (LivingEntity target : targets) {
            double max = maxHealth(target);
            target.setHealth(Math.min(max, target.getHealth() + amount));
        }
    }

    private void potion(ActionStage stage) {
        String effect = stage.string("effect", "speed").trim().toLowerCase(Locale.ROOT);
        long ticks = ActionTicks.parse(stage.parameters().get("duration"), 200L);
        int amplifier = stage.integer("amplifier", 0);
        boolean ambient = stage.bool("ambient", false);
        boolean particles = stage.bool("particles", true);
        PotionEffectType type = resolveEffect(effect);
        if (type == null) {
            throw new IllegalArgumentException("未知药水效果 " + effect);
        }
        PotionEffect effectValue = new PotionEffect(type, (int) ticks, amplifier, ambient, particles, true);
        for (LivingEntity target : targets) {
            target.addPotionEffect(effectValue);
        }
    }

    private void knockback(ActionStage stage) {
        double strength = stage.number("strength", 0.6D);
        double up = stage.number("up", stage.number("upward", 0.35D));
        for (LivingEntity target : targets) {
            Vector direction = target.getLocation().toVector().subtract(caster.getLocation().toVector());
            if (direction.lengthSquared() < 0.01D) {
                direction = caster.getEyeLocation().getDirection();
            }
            direction.setY(0.0D).normalize().multiply(strength);
            direction.setY(up);
            target.setVelocity(target.getVelocity().add(direction));
        }
    }

    private void particle(ActionStage stage) {
        List<Location> centers = new ArrayList<>();
        if (targets.isEmpty()) {
            centers.add(caster.getLocation().add(0.0D, 1.0D, 0.0D));
        } else {
            for (LivingEntity target : targets) {
                centers.add(target.getLocation().add(0.0D, 1.0D, 0.0D));
            }
        }
        String presetName = stage.string("preset", "").trim();
        ParticlePresetService presets = particlePresetService.get();
        if (presets != null && !presetName.isEmpty()) {
            ParticlePreset preset = presets.find(presetName).orElseThrow(() -> new AnimationException(
                    "PRESET_UNKNOWN", "未知粒子预设：" + presetName));
            Map<String, Object> overrides = new LinkedHashMap<>();
            for (ParticleParameter parameter : preset.parameters()) {
                if (stage.parameters().containsKey(parameter.name())) {
                    overrides.put(parameter.name(), stage.parameters().get(parameter.name()));
                }
            }
            ResolvedParticlePreset resolved = presets.resolve(presetName, overrides);
            Particle particle = resolveParticle(resolved.particle());
            if (particle == null) {
                throw new IllegalArgumentException("未知粒子 " + resolved.particle());
            }
            trace("particle preset=" + resolved.presetId()
                    + " shape=" + resolved.shape().key()
                    + " count=" + resolved.count());
            for (Location center : centers) {
                spawnPreset(center, particle, resolved);
            }
            return;
        }

        String particleName = stage.string("particle", "flame");
        int count = Math.max(1, stage.integer("count", 12));
        double offset = stage.number("offset", 0.25D);
        double speed = stage.number("speed", 0.02D);
        double radius = stage.number("radius", 1.2D);
        Particle particle = resolveParticle(particleName);
        if (particle == null) {
            throw new IllegalArgumentException("未知粒子 " + particleName);
        }
        for (Location center : centers) {
            World world = center.getWorld();
            if ("flame-ring".equalsIgnoreCase(presetName)) {
                for (int index = 0; index < count; index++) {
                    double angle = Math.PI * 2.0D * index / count;
                    Location point = center.clone().add(Math.cos(angle) * radius, 0.0D, Math.sin(angle) * radius);
                    world.spawnParticle(particle, point, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                }
            } else {
                world.spawnParticle(particle, center, count, offset, offset, offset, speed);
            }
        }
    }

    private static void spawnPreset(Location center, Particle particle, ResolvedParticlePreset resolved) {
        World world = center.getWorld();
        if (world == null) {
            return;
        }
        int count = Math.max(1, resolved.count());
        double radius = resolved.radius();
        double yOffset = resolved.yOffset();
        double speed = resolved.speed();
        switch (resolved.shape()) {
            case POINT -> world.spawnParticle(
                    particle, center, count, radius, radius, radius, speed);
            case RING -> {
                for (int index = 0; index < count; index++) {
                    double angle = Math.PI * 2.0D * index / count;
                    Location point = center.clone().add(
                            Math.cos(angle) * radius, yOffset, Math.sin(angle) * radius);
                    world.spawnParticle(particle, point, 1, 0.0D, 0.0D, 0.0D, speed);
                }
            }
            case HELIX -> {
                double height = resolved.height();
                double turns = resolved.turns();
                for (int index = 0; index < count; index++) {
                    double progress = count <= 1 ? 0.0D : (double) index / (count - 1);
                    double angle = Math.PI * 2.0D * turns * index / count;
                    Location point = center.clone().add(
                            Math.cos(angle) * radius, yOffset + height * progress, Math.sin(angle) * radius);
                    world.spawnParticle(particle, point, 1, 0.0D, 0.0D, 0.0D, speed);
                }
            }
            case SPHERE -> {
                double goldenAngle = Math.PI * (3.0D - Math.sqrt(5.0D));
                for (int index = 0; index < count; index++) {
                    double vertical = count <= 1 ? 0.0D : 1.0D - 2.0D * (index + 0.5D) / count;
                    double ring = Math.sqrt(Math.max(0.0D, 1.0D - vertical * vertical)) * radius;
                    double angle = goldenAngle * index;
                    Location point = center.clone().add(
                            Math.cos(angle) * ring,
                            yOffset + vertical * radius,
                            Math.sin(angle) * ring);
                    world.spawnParticle(particle, point, 1, 0.0D, 0.0D, 0.0D, speed);
                }
            }
        }
    }

    private void sound(ActionStage stage) {
        String key = stage.string("key", "entity.blaze.shoot");
        double volume = stage.number("volume", 1.0D);
        double pitch = stage.number("pitch", 1.0D);
        Location location = targets.isEmpty() ? caster.getLocation() : targets.get(0).getLocation();
        location.getWorld().playSound(location, key, (float) volume, (float) pitch);
    }

    private void message(ActionStage stage) {
        String raw = stage.string("text", "");
        caster.sendMessage(legacy(render(raw)));
    }

    private void title(ActionStage stage) {
        String titleText = stage.string("title", stage.string("key", ""));
        String subtitleText = stage.string("subtitle", "");
        Component titleComponent = render(titleText);
        Component subtitleComponent = render(subtitleText);
        int fadeIn = (int) ActionTicks.parse(stage.parameters().get("fade-in"), 10L);
        int stay = (int) ActionTicks.parse(stage.parameters().get("stay"), 40L);
        int fadeOut = (int) ActionTicks.parse(stage.parameters().get("fade-out"), 10L);
        String titleLine = legacy(titleComponent);
        String subtitleLine = legacy(subtitleComponent);
        for (Player player : playerTargets()) {
            player.sendTitle(titleLine, subtitleLine, fadeIn, stay, fadeOut);
        }
    }

    private void actionbar(ActionStage stage) {
        Component component = render(stage.string("text", stage.string("key", "")));
        String line = legacy(component);
        for (Player player : playerTargets()) {
            // BungeeCord 的 action bar 入口在 Spigot 与 Paper 都存在；
            // 不用 Paper 的 Player#sendActionBar(Component)，避免 Spigot 端 NoSuchMethodError。
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(line));
        }
    }

    private void command(ActionStage stage) {
        String command = stage.string("command", "");
        command = command.replace("{player}", caster.getName())
                .replace("{world}", caster.getWorld().getName());
        if (!command.isBlank()) {
            Bukkit.dispatchCommand(caster, command);
        }
    }

    private void giveItem(ActionStage stage) {
        Material material = Material.matchMaterial(stage.string("material", "stone"));
        if (material == null) {
            throw new IllegalArgumentException("未知物品材质");
        }
        int amount = Math.max(1, stage.integer("amount", 1));
        ItemStack stack = new ItemStack(material, amount);
        Map<Integer, ItemStack> leftover = caster.getInventory().addItem(stack);
        for (ItemStack item : leftover.values()) {
            caster.getWorld().dropItemNaturally(caster.getLocation(), item);
        }
    }

    private void takeItem(ActionStage stage) {
        Material material = Material.matchMaterial(stage.string("material", "stone"));
        if (material == null) {
            throw new IllegalArgumentException("未知物品材质");
        }
        int remaining = Math.max(1, stage.integer("amount", 1));
        ItemStack[] contents = caster.getInventory().getContents();
        for (int slot = 0; slot < contents.length && remaining > 0; slot++) {
            ItemStack item = contents[slot];
            if (item == null || item.getType() != material) {
                continue;
            }
            int take = Math.min(remaining, item.getAmount());
            item.setAmount(item.getAmount() - take);
            remaining -= take;
            if (item.getAmount() <= 0) {
                caster.getInventory().setItem(slot, null);
            }
        }
        if (remaining > 0) {
            throw new IllegalStateException("物品不足，缺少 " + remaining + " 个 " + material);
        }
    }

    private void teleport(ActionStage stage) {
        String mode = stage.string("mode", "to-caster").toLowerCase(Locale.ROOT);
        double range = stage.number("range", 0.0D);
        switch (mode) {
            case "to-target" -> {
                if (!targets.isEmpty()) {
                    caster.teleport(targets.get(0).getLocation());
                }
            }
            case "forward" -> {
                Location destination = caster.getLocation()
                        .add(caster.getEyeLocation().getDirection().multiply(range));
                caster.teleport(destination);
            }
            default -> {
                for (LivingEntity target : targets) {
                    target.teleport(caster.getLocation());
                }
            }
        }
    }

    private void spawnEntity(ActionStage stage) {
        EntityType type = resolveEntityType(stage.string("type", "armor_stand"));
        if (type == null) {
            throw new IllegalArgumentException("未知实体类型");
        }
        Location location = targets.isEmpty()
                ? caster.getEyeLocation().add(caster.getEyeLocation().getDirection().multiply(1.5D))
                : targets.get(0).getLocation();
        caster.getWorld().spawnEntity(location, type);
    }

    private void projectile(ActionStage stage) {
        EntityType type = resolveEntityType(stage.string("type", "small_fireball"));
        if (type == null) {
            throw new IllegalArgumentException("未知抛射物类型");
        }
        double speed = stage.number("speed", 1.2D);
        Location location = caster.getEyeLocation();
        Entity entity = caster.getWorld().spawnEntity(location, type);
        if (entity instanceof Projectile projectile) {
            projectile.setShooter(caster);
            projectile.setVelocity(caster.getEyeLocation().getDirection().normalize().multiply(speed));
        }
    }

    private void selectRay(ActionStage stage) {
        ActionTarget target = new ActionTarget(
                "ray",
                stage.number("range", line.target().range()),
                line.target().radius(),
                stage.integer("max-targets", line.target().maxTargets()),
                stage.bool("through-wall", false),
                stage.bool("allow-empty", false),
                "caster");
        replaceTargets(targetResolver.resolve(caster, context, target, line.target().maxTargets()));
    }

    private void selectArea(ActionStage stage) {
        ActionTarget target = new ActionTarget(
                "area",
                line.target().range(),
                stage.number("radius", line.target().radius()),
                stage.integer("max-targets", line.target().maxTargets()),
                false,
                stage.bool("allow-empty", false),
                stage.string("center", line.target().center()));
        replaceTargets(targetResolver.resolve(caster, context, target, line.target().maxTargets()));
    }

    private void replaceTargets(List<LivingEntity> replacements) {
        targets.clear();
        targets.addAll(replacements);
        hits = targets.size();
        trace("targets now=" + hits);
    }

    private void repeat(ActionStage stage, Runnable next) {
        int times = Math.max(1, stage.integer("times", 1));
        long interval = ActionTicks.parse(stage.parameters().get("interval"), 0L);
        runRepeat(stage.children(), times, interval, 0, next);
    }

    private void runRepeat(List<ActionStage> children, int times, long interval, int iteration, Runnable next) {
        if (cancelled) {
            return;
        }
        if (iteration >= times) {
            next.run();
            return;
        }
        runSequence(children, 0, () -> {
            if (iteration + 1 >= times) {
                next.run();
            } else if (interval > 0L) {
                schedule(interval, () -> runRepeat(children, times, interval, iteration + 1, next));
            } else {
                runRepeat(children, times, interval, iteration + 1, next);
            }
        });
    }

    private void schedule(long ticks, Runnable task) {
        scheduled = true;
        OctantTask handle = scheduler.delay(ticks, () -> {
            if (cancelled) {
                return;
            }
            task.run();
        });
        tasks.add(handle);
        tasks.removeIf(OctantTask::isDone);
    }

    private void finish() {
        if (cancelled) {
            return;
        }
        completed = true;
        tasks.removeIf(OctantTask::isDone);
        scheduled = !tasks.isEmpty();
    }

    private void fail(ActionFailure kind, String reason) {
        if (cancelled) {
            return;
        }
        stopTimelines();
        failure = kind;
        message = reason == null ? "" : reason;
        completed = false;
        trace("failed " + kind + " " + message);
    }

    /**
     * require 阶段：条件不成立时主动中止整条管线（{@code REQUIREMENT_NOT_MET}），
     * 而不是记作阶段失败；求值抛错仍走 {@link #runSequence} 的失败处理，
     * 从而保留 {@code continue-on-error} 语义。
     */
    private void requireStage(ActionStage stage, Runnable next) {
        String condition = stage.string("condition", "").trim();
        RequireGate gate = requireGate;
        if (gate == null) {
            throw new IllegalStateException("script 模块未启用，无法执行 require 阶段");
        }
        String reason = gate.failureReason(
                stage, context, variables.snapshot(), caster, targets, energyProvider);
        if (reason == null) {
            trace("require ok: " + condition);
            next.run();
            return;
        }
        trace("require blocked: " + condition);
        abort(ActionFailure.REQUIREMENT_NOT_MET, reason);
    }

    /**
     * condition 阶段：表达式必须返回布尔值；成立执行 then 子管线（{@link ActionStage#children()}），
     * 否则执行可选的 else 子管线（{@link ActionStage#elseChildren()}）。求值异常走
     * {@link #runSequence} 的失败处理，因此尊重 {@code continue-on-error}（忽略时跳过整个
     * 分支阶段并继续后续阶段）。两条分支共享当前执行的局部变量作用域。
     */
    private void conditionStage(ActionStage stage, Runnable next) {
        String expression = stage.string("condition", "").trim();
        RequireGate gate = requireGate;
        if (gate == null) {
            throw new IllegalStateException("script 模块未启用，无法执行 condition 阶段");
        }
        if (expression.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "condition 阶段缺少 condition");
        }
        boolean matched = gate.test(
                expression, context, variables.snapshot(), caster, targets, energyProvider);
        trace("condition " + (matched ? "true" : "false") + ": " + expression);
        runSequence(matched ? stage.children() : stage.elseChildren(), 0, next);
    }

    /**
     * set-var 阶段：将表达式结果写入当前执行的局部变量作用域。
     *
     * <p>编译期已校验目标白名单与只读限制；这里再做一次运行期防御，避免绕过编译器
     * 直接构造 {@link ActionLine} 时写入内置变量或白名单外名字。</p>
     */
    private void setVarStage(ActionStage stage, Runnable next) {
        String name = stage.string("name", "").trim();
        String source = stage.string("value", "").trim();
        RequireGate gate = requireGate;
        if (gate == null) {
            throw new IllegalStateException("script 模块未启用，无法执行 set-var 阶段");
        }
        if (name.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "set-var 阶段缺少 name");
        }
        if (source.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "set-var 阶段缺少 value");
        }
        if (!gate.writable(name)) {
            throw new ExpressionException("SCRIPT_ARGUMENT", 0,
                    "set-var 目标变量不可写：" + name
                            + "（必须在白名单内且不能是只读内置变量）");
        }
        ExpressionValue value = gate.evaluate(
                source, context, variables.snapshot(), caster, targets, energyProvider);
        Object raw = value.raw();
        variables.set(name, raw);
        String shown = ActionVariables.format(raw);
        trace("set-var " + name + "=" + (shown == null ? "?" : shortText(shown)));
        next.run();
    }

    private void abort(ActionFailure kind, String reason) {
        if (cancelled) {
            return;
        }
        stopTimelines();
        failure = kind;
        message = reason == null ? "" : reason;
        completed = true;
        tasks.removeIf(OctantTask::isDone);
        scheduled = !tasks.isEmpty();
        trace("aborted " + kind + " " + message);
    }

    private void stopTimelines() {
        if (timelines.isEmpty()) {
            return;
        }
        List<AnimationHandle> handles = new ArrayList<>(timelines);
        timelines.clear();
        for (AnimationHandle handle : handles) {
            try {
                handle.stop();
            } catch (RuntimeException ignored) {
                // 清理路径不再抛出，避免遮盖原始失败原因
            }
        }
    }

    private void timelineStage(ActionStage stage, Runnable next) {
        AnimationService animations = animationService.get();
        if (animations == null) {
            throw new IllegalStateException("animation 模块未启用，无法执行 timeline 阶段");
        }
        ParticlePresetService presetsService = particlePresetService.get();
        if (presetsService == null) {
            throw new IllegalStateException("animation 模块未启用，无法解析粒子预设");
        }
        String rawAnimation = stage.string("animation", "").trim();
        AnimationDefinition definition = resolveTimelineDefinition(animations, rawAnimation);
        if (definition.loop()) {
            throw new IllegalArgumentException("timeline 阶段只支持非循环时间线：" + definition.id());
        }
        String presetName = stage.string("preset", "").trim();
        ParticlePreset preset = presetsService.find(presetName).orElseThrow(() -> new AnimationException(
                "PRESET_UNKNOWN", "未知粒子预设：" + presetName));
        int every = stage.integer("every", 1);
        if (every < 1 || every > 72000) {
            throw new IllegalArgumentException("timeline.every 必须在 1..72000 之间");
        }
        List<TimelineBinding> bindings = timelineBindings(stage, preset, definition);
        validateTimelineRanges(definition, bindings);
        List<TimelineSound> sounds = timelineSounds(stage, definition);
        ResolvedParticlePreset baseResolved = presetsService.resolve(preset.id(), Map.of());
        if (resolveParticle(baseResolved.particle()) == null) {
            throw new IllegalArgumentException("未知粒子 " + baseResolved.particle());
        }
        trace("timeline animation=" + definition.id()
                + " preset=" + preset.id()
                + " bindings=" + bindings.size()
                + " every=" + every
                + " ticks=" + definition.durationTicks()
                + (sounds.isEmpty() ? "" : " sounds=" + sounds.size()));
        String scopeKey = "action:" + caster.getUniqueId() + ":" + UUID.randomUUID();
        AnimationListener listener = (handle, sample) -> {
            if (cancelled || completed) {
                handle.stop();
                timelines.remove(handle);
                return;
            }
            try {
                if (sample.tick() % every == 0L || sample.finished()) {
                    emitTimelineFrame(presetsService, preset, bindings, sample.tick());
                }
                playTimelineSounds(sounds, sample.tick());
            } catch (RuntimeException error) {
                handle.stop();
                timelines.remove(handle);
                if (stage.continueOnError()) {
                    trace("stage#" + stageIndex + " timeline failed (ignored): " + shortMessage(error));
                    next.run();
                } else {
                    abort(ActionFailure.STAGE_FAILED, "阶段 timeline 失败：" + shortMessage(error));
                }
                return;
            }
            if (sample.finished()) {
                timelines.remove(handle);
                trace("timeline finished animation=" + definition.id() + " ticks=" + sample.tick());
                next.run();
            }
        };
        AnimationHandle handle = animations.play(
                definition.id(), scopeKey, definition.priority(), listener);
        if (handle.active() && !cancelled && !completed) {
            timelines.add(handle);
            scheduled = true;
        }
    }

    private void emitTimelineFrame(
            ParticlePresetService presetsService,
            ParticlePreset preset,
            List<TimelineBinding> bindings,
            long tick) {
        Map<String, Object> overrides = new LinkedHashMap<>();
        for (TimelineBinding binding : bindings) {
            overrides.put(binding.parameter(),
                    timelineValue(binding.schema(), binding.track().sample(tick)));
        }
        ResolvedParticlePreset resolved = presetsService.resolve(preset.id(), overrides);
        Particle particle = resolveParticle(resolved.particle());
        if (particle == null) {
            throw new IllegalArgumentException("未知粒子 " + resolved.particle());
        }
        for (Location center : timelineCenters()) {
            spawnPreset(center, particle, resolved);
        }
    }

    private List<Location> timelineCenters() {
        List<Location> centers = new ArrayList<>();
        for (LivingEntity target : targets) {
            if (target == null || !target.isValid()) {
                continue;
            }
            Location location = target.getLocation();
            if (location != null && location.getWorld() != null) {
                centers.add(location.clone().add(0.0D, 1.0D, 0.0D));
            }
        }
        if (centers.isEmpty()) {
            Location location = caster.getLocation();
            if (location != null && location.getWorld() != null) {
                centers.add(location.clone().add(0.0D, 1.0D, 0.0D));
            }
        }
        return centers;
    }

    private void playTimelineSounds(List<TimelineSound> sounds, long tick) {
        if (sounds.isEmpty()) {
            return;
        }
        List<Location> centers = null;
        for (TimelineSound sound : sounds) {
            if (sound.at() != tick) {
                continue;
            }
            if (centers == null) {
                centers = timelineCenters();
            }
            for (Location center : centers) {
                center.getWorld().playSound(center, sound.key(), (float) sound.volume(), (float) sound.pitch());
            }
            trace("timeline sound key=" + sound.key()
                    + " tick=" + sound.at()
                    + " volume=" + sound.volume()
                    + " pitch=" + sound.pitch()
                    + " centers=" + centers.size());
        }
    }

    private static AnimationDefinition resolveTimelineDefinition(AnimationService animations, String raw) {
        String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            throw new AnimationException("ANIMATION_UNKNOWN", "未知时间线：");
        }
        String canonical = key.contains(":") ? key : "octant:" + key;
        return animations.find(canonical).orElseThrow(() -> new AnimationException(
                "ANIMATION_UNKNOWN", "未知时间线：" + raw));
    }

    private static List<TimelineBinding> timelineBindings(
            ActionStage stage,
            ParticlePreset preset,
            AnimationDefinition definition) {
        Object raw = stage.parameters().get("bindings");
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("timeline.bindings 必须是「预设参数: 轨道名」映射");
        }
        List<TimelineBinding> bindings = new ArrayList<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String parameterName = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
            if (parameterName.isEmpty()) {
                throw new IllegalArgumentException("timeline.bindings 参数名不能为空");
            }
            Object rawTrack = entry.getValue();
            if (!(rawTrack instanceof CharSequence text) || text.toString().isBlank()) {
                throw new IllegalArgumentException(
                        "timeline.bindings." + parameterName + " 必须是非空轨道名");
            }
            String trackName = text.toString().trim().toLowerCase(Locale.ROOT);
            ParticleParameter schema = preset.parameter(parameterName).orElseThrow(() -> new AnimationException(
                    "PRESET_PARAMETER_UNKNOWN",
                    "预设 " + preset.id() + " 不支持参数 " + parameterName));
            if (schema.kind() == ParticleParameterKind.PARTICLE) {
                throw new AnimationException("PRESET_PARAMETER_INVALID",
                        "预设参数 " + parameterName + " 不能绑定时间线轨道");
            }
            AnimationTrack track = definition.track(trackName).orElseThrow(() ->
                    new IllegalArgumentException("时间线 " + definition.id() + " 没有轨道 " + trackName));
            for (TimelineBinding existing : bindings) {
                if (existing.parameter().equals(parameterName)) {
                    throw new IllegalArgumentException("timeline.bindings 重复参数：" + parameterName);
                }
            }
            bindings.add(new TimelineBinding(parameterName, schema, track));
        }
        return List.copyOf(bindings);
    }

    private static void validateTimelineRanges(
            AnimationDefinition definition,
            List<TimelineBinding> bindings) {
        if (bindings.isEmpty()) {
            return;
        }
        java.util.SortedSet<Long> ticks = new java.util.TreeSet<>();
        ticks.add(0L);
        ticks.add(definition.durationTicks());
        for (TimelineBinding binding : bindings) {
            for (var keyframe : binding.track().keyframes()) {
                ticks.add(keyframe.tick());
            }
        }
        for (TimelineBinding binding : bindings) {
            for (long tick : ticks) {
                Object value = timelineValue(binding.schema(), binding.track().sample(tick));
                double numeric = ((Number) value).doubleValue();
                if (!Double.isFinite(numeric)
                        || numeric < binding.schema().min()
                        || numeric > binding.schema().max()) {
                    throw new AnimationException("PRESET_PARAMETER_INVALID",
                            "参数 " + binding.parameter() + " 绑定轨道 " + binding.track().name()
                                    + " 在 tick " + tick + " 取值 " + numeric
                                    + " 必须在 " + binding.schema().min() + ".." + binding.schema().max());
                }
            }
        }
    }

    private static Object timelineValue(ParticleParameter schema, double raw) {
        if (!Double.isFinite(raw)) {
            return raw;
        }
        return schema.kind() == ParticleParameterKind.INTEGER ? (Object) Math.round(raw) : (Object) raw;
    }

    private static List<TimelineSound> timelineSounds(ActionStage stage, AnimationDefinition definition) {
        Object raw = stage.parameters().get("sounds");
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("timeline.sounds 必须是音效提示列表");
        }
        List<TimelineSound> sounds = new ArrayList<>();
        for (int index = 0; index < list.size(); index++) {
            Object item = list.get(index);
            String base = "timeline.sounds[" + index + "]";
            if (!(item instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException(base + " 必须是映射");
            }
            for (Object rawKey : map.keySet()) {
                String field = String.valueOf(rawKey);
                if (!java.util.Set.of("at", "key", "volume", "pitch").contains(field)) {
                    throw new IllegalArgumentException(base + " 包含未知字段：" + field);
                }
            }
            Object keyRaw = map.get("key");
            if (!(keyRaw instanceof CharSequence keyText) || keyText.toString().isBlank()) {
                throw new IllegalArgumentException(base + ".key 必须是非空音效 key");
            }
            String key = keyText.toString().trim();
            Object atRaw = map.get("at");
            double atNumber = atRaw instanceof Number number ? number.doubleValue() : Double.NaN;
            if (!Double.isFinite(atNumber)
                    || atNumber != Math.rint(atNumber)
                    || atNumber < 0.0D
                    || atNumber > 72000.0D) {
                throw new IllegalArgumentException(base + ".at 必须是 0..72000 的整数 tick");
            }
            long at = (long) atNumber;
            if (at > definition.durationTicks()) {
                throw new IllegalArgumentException(base + ".at 不能超过时间线时长 "
                        + definition.durationTicks() + " tick");
            }
            double volume = timelineNumberField(map, "volume", 1.0D, 0.0D, 10.0D, base + ".volume");
            double pitch = timelineNumberField(map, "pitch", 1.0D, 0.5D, 2.0D, base + ".pitch");
            sounds.add(new TimelineSound(at, key, volume, pitch));
        }
        return List.copyOf(sounds);
    }

    private static double timelineNumberField(
            Map<?, ?> map,
            String field,
            double fallback,
            double min,
            double max,
            String path) {
        Object raw = map.get(field);
        if (raw == null) {
            return fallback;
        }
        double value = raw instanceof Number number ? number.doubleValue() : Double.NaN;
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(path + " 必须是 " + min + ".." + max + " 的数值");
        }
        return value;
    }

    private record TimelineBinding(String parameter, ParticleParameter schema, AnimationTrack track) {
    }

    private record TimelineSound(long at, String key, double volume, double pitch) {
    }

    private Component render(String raw) {
        return text.render(raw, placeholders(), TextContext.SERVER);
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacySection().serialize(component);
    }

    private Map<String, String> placeholders() {
        Map<String, String> values = new LinkedHashMap<>(variables.placeholders());
        values.putAll(context.placeholders());
        values.put("player", caster.getName());
        values.put("world", caster.getWorld().getName());
        if (!targets.isEmpty()) {
            LivingEntity target = targets.get(0);
            values.put("target", target instanceof Player player ? player.getName() : target.getType().name());
            if (target instanceof Player player) {
                values.put("target_uuid", player.getUniqueId().toString());
            }
        } else {
            values.put("target", "");
        }
        return values;
    }

    private List<Player> playerTargets() {
        List<Player> players = new ArrayList<>();
        for (LivingEntity target : targets) {
            if (target instanceof Player player && player.isOnline()) {
                players.add(player);
            }
        }
        if (players.isEmpty() && caster.isOnline()) {
            players.add(caster);
        }
        return players;
    }

    private void trace(String text) {
        if (trace.size() < MAX_TRACE) {
            trace.add(text);
        }
    }

    private static double maxHealth(LivingEntity entity) {
        if (entity.getAttribute(Attribute.MAX_HEALTH) == null) {
            return 20.0D;
        }
        return entity.getAttribute(Attribute.MAX_HEALTH).getValue();
    }

    private static PotionEffectType resolveEffect(String raw) {
        String key = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        PotionEffectType type = PotionEffectType.getByName(key);
        if (type != null) {
            return type;
        }
        return PotionEffectType.getByKey(NamespacedKey.minecraft(key));
    }

    private static Particle resolveParticle(String raw) {
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (key.contains(":")) {
            key = key.substring(key.indexOf(':') + 1);
        }
        try {
            return Particle.valueOf(key.toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static EntityType resolveEntityType(String raw) {
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (key.contains(":")) {
            key = key.substring(key.indexOf(':') + 1);
        }
        try {
            return EntityType.valueOf(key.toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String shortMessage(Throwable throwable) {
        String message = throwable instanceof ExpressionException expression
                ? expression.format()
                : throwable.getMessage();
        if (message == null || message.isBlank()) {
            return throwable.getClass().getSimpleName();
        }
        return shortText(message);
    }

    private static String shortText(String message) {
        return message.length() > 120 ? message.substring(0, 120) : message;
    }

    /** 供执行器查询释放者，避免重复解析。 */
    UUID casterId() {
        return caster.getUniqueId();
    }
}
