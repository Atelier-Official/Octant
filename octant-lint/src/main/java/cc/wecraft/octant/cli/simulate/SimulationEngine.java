package cc.wecraft.octant.cli.simulate;

import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.ActionTarget;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.ParticleParameter;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionValue;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;
import cc.wecraft.octant.internal.script.ScriptSettings;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

/**
 * 纯 JVM 模拟目标执行管线。
 *
 * <p>不触碰 Bukkit：用虚拟施法者/目标/能量池/物品时间线与虚拟 tick 调度器执行
 * {@link ActionLine}，拦截顺序对齐 {@code SimpleActionRunner}，阶段语义对齐
 * {@code ActionExecution} 的可离线部分；延迟与重复在同一虚拟时钟中推进，输出
 * 伤害、治疗、能量消耗、冷却与逐事件 tick 采样。</p>
 *
 * <p>限制：不跑护甲/事件/药水注册表/真实几何/背包与命令派发；详见
 * {@code docs/48-离线校验与模拟目标.md}。</p>
 */
public final class SimulationEngine {

    private static final int MAX_TRACE = 128;

    private SimulationEngine() {
    }

    public static SimulationResult run(
            ActionLine line,
            SimulationRequest request,
            ScriptSettings scriptSettings,
            ParticlePresetService presets) {
        return run(line, request, scriptSettings, presets, Map.of());
    }

    public static SimulationResult run(
            ActionLine line,
            SimulationRequest request,
            ScriptSettings scriptSettings,
            ParticlePresetService presets,
            Map<String, AnimationDefinition> animations) {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(scriptSettings, "scriptSettings");
        ParticlePresetService presetService = presets == null
                ? new SimpleParticlePresetService(AnimationLimits.defaults())
                : presets;
        Map<String, AnimationDefinition> definitions = animations == null ? Map.of() : animations;
        Map<String, SimulationResult.AnimationSamples> animationSamples = sampleAnimations(
                request, definitions);
        Run run = new Run(line, request, scriptSettings, presetService, animationSamples, definitions);
        return run.execute();
    }

    private static Map<String, SimulationResult.AnimationSamples> sampleAnimations(
            SimulationRequest request, Map<String, AnimationDefinition> definitions) {
        if (request.animationIds().isEmpty()) {
            return Map.of();
        }
        Map<String, SimulationResult.AnimationSamples> result = new LinkedHashMap<>();
        for (String rawId : request.animationIds()) {
            String id = canonicalAnimationId(rawId);
            AnimationDefinition definition = definitions.get(id);
            if (definition == null) {
                throw new IllegalArgumentException("未知时间线：" + rawId
                        + "（可用：" + String.join(", ", new java.util.TreeSet<>(definitions.keySet())) + "）");
            }
            long step = request.animationStep() > 0
                    ? request.animationStep()
                    : Math.max(1L, (long) Math.ceil(definition.durationTicks() / 120.0D));
            List<Long> ticks = new ArrayList<>();
            ticks.add(0L);
            for (long tick = step; tick < definition.durationTicks(); tick += step) {
                ticks.add(tick);
            }
            if (definition.durationTicks() > 0L
                    && !ticks.get(ticks.size() - 1).equals(definition.durationTicks())) {
                ticks.add(definition.durationTicks());
            }
            List<SimulationResult.AnimationFrame> frames = new ArrayList<>(ticks.size());
            for (long tick : ticks) {
                Map<String, Double> values = new LinkedHashMap<>();
                for (AnimationTrack track : definition.tracks()) {
                    values.put(track.name(), track.sample(tick));
                }
                frames.add(new SimulationResult.AnimationFrame(tick, values));
            }
            result.put(definition.id(), new SimulationResult.AnimationSamples(
                    definition.id(), definition.durationTicks(), definition.loop(),
                    definition.priority(), step, frames));
        }
        return result;
    }

    private static String canonicalAnimationId(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return value;
        }
        return value.indexOf(':') >= 0 ? value : "octant:" + value;
    }

    private static Object timelineValue(ParticleParameter schema, double raw) {
        if (!Double.isFinite(raw)) {
            return raw;
        }
        return schema.kind() == cc.wecraft.octant.api.animation.ParticleParameterKind.INTEGER
                ? (Object) Math.round(raw) : (Object) raw;
    }

    private record TimelineBinding(String parameter, ParticleParameter schema, AnimationTrack track) {
    }

    private record TimelineSound(long at, String key, double volume, double pitch) {
    }

    private static final class Run {

        private final ActionLine line;
        private final SimulationRequest request;
        private final SimulationExpressions expressions;
        private final ParticlePresetService presets;
        private final Map<String, SimulationResult.AnimationSamples> animationSamples;
        private final Map<String, AnimationDefinition> definitions;

        private final DummyEntity caster;
        private final List<DummyEntity> pool = new ArrayList<>();
        private final List<DummyEntity> targets = new ArrayList<>();
        private final Map<String, Object> contextVariables;
        private final Map<String, Object> runtimeVariables = new LinkedHashMap<>();
        private final Random random;
        private final PriorityQueue<ScheduledTask> queue = new PriorityQueue<>(
                Comparator.comparingLong(ScheduledTask::tick).thenComparingLong(ScheduledTask::sequence));
        private long sequence = 0L;

        private double energyInitial;
        private double energyRemaining;
        private int energyCost = 0;
        private int hits = 0;
        private long cooldownTicks = 0L;
        private boolean cooldownSet = false;
        private double damageDealt = 0.0D;
        private double healDone = 0.0D;
        private ActionFailure failure = ActionFailure.NONE;
        private String message = "";
        private boolean truncated = false;
        private boolean finished = false;
        private int stageIndex = 0;
        private long currentTick = 0L;

        private final List<String> trace = new ArrayList<>();
        private final List<SimulationResult.TimelineSample> timeline = new ArrayList<>();
        private List<SimulationResult.SimEvent> tickEvents = new ArrayList<>();
        private boolean tickTouched = false;

        private Run(ActionLine line, SimulationRequest request, ScriptSettings scriptSettings,
                    ParticlePresetService presets,
                    Map<String, SimulationResult.AnimationSamples> animationSamples,
                    Map<String, AnimationDefinition> definitions) {
            this.line = line;
            this.request = request;
            this.expressions = new SimulationExpressions(scriptSettings);
            this.presets = presets;
            this.animationSamples = animationSamples;
            this.definitions = definitions;
            this.caster = new DummyEntity(new UUID(0L, 1L), "caster", "player",
                    request.casterMaxHealth(), request.casterHealth());
            for (int index = 1; index <= request.targetCount(); index++) {
                pool.add(new DummyEntity(new UUID(0L, 1000L + index), "target-" + index,
                        request.targetType(), request.targetMaxHealth(), request.targetHealth()));
            }
            this.contextVariables = new LinkedHashMap<>(request.variables());
            this.random = new Random(request.seed());
            this.energyInitial = request.energy();
            this.energyRemaining = request.energy();
            this.cooldownTicks = line.cooldownTicks();
        }

        private SimulationResult execute() {
            boolean started = beginCast();
            if (started) {
                runSequence(line.stages(), 0, this::finish);
                recordSample(currentTick);
                while (!stopped() && !queue.isEmpty()) {
                    long nextTick = queue.peek().tick();
                    if (nextTick > request.maxTicks()) {
                        truncated = true;
                        failure = ActionFailure.STAGE_FAILED;
                        message = "模拟超过 max-ticks=" + request.maxTicks() + "（下一任务在 tick " + nextTick + "）";
                        trace("truncated nextTick=" + nextTick + " maxTicks=" + request.maxTicks());
                        event("truncate", "nextTick", nextTick, "maxTicks", request.maxTicks());
                        recordSample(currentTick);
                        break;
                    }
                    currentTick = nextTick;
                    List<ScheduledTask> due = new ArrayList<>();
                    while (!queue.isEmpty() && queue.peek().tick() == currentTick) {
                        due.add(queue.poll());
                    }
                    for (ScheduledTask task : due) {
                        if (stopped()) {
                            break;
                        }
                        try {
                            task.action().run();
                        } catch (RuntimeException error) {
                            failure = ActionFailure.STAGE_FAILED;
                            message = "模拟任务异常：" + shortMessage(error);
                            trace("failed STAGE_FAILED " + message);
                            event("fail", "failure", failure.name(), "message", message);
                            queue.clear();
                            break;
                        }
                    }
                    recordSample(currentTick);
                }
            } else {
                recordSample(0L);
            }
            queue.clear();
            boolean success = !truncated && failure == ActionFailure.NONE;
            List<SimulationResult.TargetState> targetStates = new ArrayList<>(targets.size());
            for (DummyEntity target : targets) {
                targetStates.add(state(target));
            }
            return new SimulationResult(
                    line.id(), success, failure, message, hits, energyCost, cooldownTicks, cooldownSet,
                    energyInitial, energyRemaining, damageDealt, healDone,
                    caster.health, caster.maxHealth, targetStates,
                    timeline, trace, truncated, animationSamples);
        }

        // ------------------------------------------------------------ cast entry

        private boolean beginCast() {
            if (!request.permission() && !line.permission().isBlank()) {
                failImmediate(ActionFailure.PERMISSION, "缺少权限 " + line.permission());
                return false;
            }
            List<ActionStage> leading = leadingRequires(line.stages());
            List<DummyEntity> resolved = null;
            if (!leading.isEmpty()) {
                resolved = resolveInitialTargets();
                if (resolved.isEmpty() && !line.target().allowEmpty()) {
                    failImmediate(ActionFailure.TARGET_MISSING, "没有命中目标");
                    return false;
                }
                int index = 0;
                for (ActionStage stage : leading) {
                    index++;
                    String condition = stage.string("condition", "").trim();
                    try {
                        String reason = expressions.failureReason(
                                stage, caster, resolved, contextVariables, Map.of(),
                                energyRemaining, request.world(), request.trigger());
                        if (reason != null) {
                            trace("require blocked: " + condition);
                            failImmediate(ActionFailure.REQUIREMENT_NOT_MET, reason);
                            return false;
                        }
                    } catch (RuntimeException error) {
                        String detail = shortMessage(error);
                        trace("stage#" + index + " require failed");
                        failImmediate(ActionFailure.STAGE_FAILED, "阶段 require 失败：" + detail);
                        return false;
                    }
                }
            }
            if (request.cooldownRemaining() > 0L) {
                failImmediate(ActionFailure.COOLDOWN, "冷却剩余 " + request.cooldownRemaining() + " tick");
                return false;
            }
            int cost = 0;
            if (line.energy() > 0) {
                if (energyRemaining < line.energy()) {
                    failImmediate(ActionFailure.ENERGY,
                            "能量不足，需要 " + line.energy() + "，当前 " + SimulationResult.display(energyRemaining));
                    return false;
                }
                cost = line.energy();
            }
            if (resolved == null) {
                resolved = resolveInitialTargets();
                if (resolved.isEmpty() && !line.target().allowEmpty()) {
                    failImmediate(ActionFailure.TARGET_MISSING, "没有命中目标");
                    return false;
                }
            }
            if (cost > 0) {
                if (energyRemaining < cost) {
                    failImmediate(ActionFailure.ENERGY, "能量扣除失败");
                    return false;
                }
                energyRemaining -= cost;
            }
            energyCost = cost;
            cooldownSet = line.cooldownTicks() > 0L;
            targets.clear();
            targets.addAll(resolved);
            hits = targets.size();
            trace("targets=" + targets.size() + " trigger=" + request.trigger());
            return true;
        }

        private void failImmediate(ActionFailure kind, String reason) {
            failure = kind;
            message = reason == null ? "" : reason;
            event("fail", "failure", kind.name(), "message", message);
        }

        private List<DummyEntity> resolveInitialTargets() {
            ActionTarget target = line.target();
            int cap = Math.max(1, target.maxTargets());
            return switch (target.type()) {
                case "self" -> List.of(caster);
                case "marker" -> List.of();
                case "ray" -> pool.isEmpty() ? List.of() : List.of(pool.get(0));
                case "nearby", "area" -> pool.subList(0, Math.min(cap, pool.size()));
                case "party" -> {
                    List<DummyEntity> result = new ArrayList<>();
                    result.add(caster);
                    int remaining = cap - 1;
                    if (remaining > 0) {
                        result.addAll(pool.subList(0, Math.min(remaining, pool.size())));
                    }
                    yield List.copyOf(result);
                }
                default -> pool.subList(0, Math.min(cap, pool.size()));
            };
        }

        private static List<ActionStage> leadingRequires(List<ActionStage> stages) {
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

        // ------------------------------------------------------------ pipeline

        private boolean stopped() {
            return failure != ActionFailure.NONE || truncated;
        }

        private void runSequence(List<ActionStage> stages, int index, Runnable done) {
            if (stopped()) {
                return;
            }
            if (index >= stages.size()) {
                done.run();
                return;
            }
            ActionStage stage = stages.get(index);
            int thisStage = ++stageIndex;
            trace("stage#" + thisStage + " " + stage.type());
            try {
                executeStage(stage, thisStage, () -> runSequence(stages, index + 1, done));
            } catch (RuntimeException error) {
                String detail = shortMessage(error);
                if (stage.continueOnError()) {
                    trace("stage#" + thisStage + " " + stage.type() + " failed (ignored): " + detail);
                    event("stage-failed", "stage", thisStage, "type", stage.type(),
                            "error", detail, "ignored", true);
                    runSequence(stages, index + 1, done);
                } else {
                    String reason = "阶段 " + stage.type() + " 失败：" + detail;
                    trace("failed STAGE_FAILED " + reason);
                    event("fail", "failure", ActionFailure.STAGE_FAILED.name(), "message", reason);
                    failure = ActionFailure.STAGE_FAILED;
                    message = reason;
                    queue.clear();
                }
            }
        }

        private void executeStage(ActionStage stage, int stageNo, Runnable next) {
            String type = stage.type();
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
                    long ticks = SimulationTicks.parse(stage.parameters().get("duration"), 1L);
                    event("delay", "ticks", ticks);
                    if (ticks <= 0L) {
                        next.run();
                    } else {
                        schedule(ticks, next);
                    }
                }
                case "repeat" -> repeat(stage, next);
                case "probability" -> {
                    double chance = stage.number("chance", 0.0D);
                    double roll = random.nextDouble();
                    boolean hit = roll < chance;
                    event("probability", "chance", chance, "roll", roll, "hit", hit);
                    if (hit) {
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
                    trace("unknown runtime stage " + type);
                    event("stage-unsupported", "stage", stageNo, "type", type);
                    next.run();
                }
            }
        }

        private void damage(ActionStage stage) {
            double amount = stage.number("amount", 0.0D);
            int live = 0;
            for (DummyEntity target : targets) {
                if (!target.alive) {
                    continue;
                }
                double applied = target.damage(amount);
                damageDealt += applied;
                live++;
                event("damage", "target", target.name, "amount", amount,
                        "applied", applied, "healthAfter", target.health);
            }
            if (live == 0) {
                event("damage", "targets", 0, "amount", amount);
            }
        }

        private void heal(ActionStage stage) {
            double amount = stage.number("amount", 0.0D);
            int live = 0;
            for (DummyEntity target : targets) {
                if (!target.alive) {
                    continue;
                }
                double delta = target.heal(amount);
                if (delta > 0.0D) {
                    healDone += delta;
                }
                live++;
                event("heal", "target", target.name, "amount", amount,
                        "applied", delta, "healthAfter", target.health);
            }
            if (live == 0) {
                event("heal", "targets", 0, "amount", amount);
            }
        }

        private void potion(ActionStage stage) {
            String effect = stage.string("effect", "speed").trim().toLowerCase(Locale.ROOT);
            long duration = SimulationTicks.parse(stage.parameters().get("duration"), 200L);
            int amplifier = stage.integer("amplifier", 0);
            int live = (int) targets.stream().filter(target -> target.alive).count();
            event("potion", "effect", effect, "durationTicks", duration, "amplifier", amplifier, "targets", live);
        }

        private void knockback(ActionStage stage) {
            double strength = stage.number("strength", 0.6D);
            double up = stage.number("up", stage.number("upward", 0.35D));
            int live = (int) targets.stream().filter(target -> target.alive).count();
            event("knockback", "strength", strength, "up", up, "targets", live);
        }

        private void timelineStage(ActionStage stage, Runnable next) {
            String rawAnimation = stage.string("animation", "").trim();
            String id = canonicalAnimationId(rawAnimation);
            AnimationDefinition definition = definitions.get(id);
            if (definition == null) {
                throw new AnimationException("ANIMATION_UNKNOWN", "未知时间线：" + rawAnimation);
            }
            if (definition.loop()) {
                throw new IllegalArgumentException("timeline 阶段只支持非循环时间线：" + definition.id());
            }
            String presetName = stage.string("preset", "").trim();
            ParticlePreset preset = presets.find(presetName).orElseThrow(() -> new AnimationException(
                    "PRESET_UNKNOWN", "未知粒子预设：" + presetName));
            int every = stage.integer("every", 1);
            if (every < 1 || every > 72000) {
                throw new IllegalArgumentException("timeline.every 必须在 1..72000 之间");
            }
            List<TimelineBinding> bindings = timelineBindings(stage, preset, definition);
            validateTimelineRanges(definition, bindings);
            List<TimelineSound> sounds = timelineSounds(stage, definition);
            ResolvedParticlePreset base = presets.resolve(preset.id(), Map.of());
            if (base.count() <= 0) {
                throw new AnimationException("PRESET_LIMIT", "预设粒子数必须 > 0");
            }
            long duration = definition.durationTicks();
            int emissions = 0;
            for (long tick = 0L; tick <= duration; tick++) {
                if (tick % every != 0L && tick != duration) {
                    continue;
                }
                emissions++;
                Map<String, Object> overrides = new LinkedHashMap<>();
                for (TimelineBinding binding : bindings) {
                    overrides.put(binding.parameter(),
                            timelineValue(binding.schema(), binding.track().sample(tick)));
                }
                ResolvedParticlePreset resolved = presets.resolve(preset.id(), overrides);
                if (resolved.count() <= 0) {
                    throw new AnimationException("PRESET_LIMIT", "预设粒子数必须 > 0");
                }
            }
            trace("timeline animation=" + definition.id()
                    + " preset=" + preset.id()
                    + " bindings=" + bindings.size()
                    + " every=" + every
                    + " ticks=" + duration
                    + (sounds.isEmpty() ? "" : " sounds=" + sounds.size()));
            event("timeline", "animation", definition.id(), "preset", preset.id(),
                    "every", every, "bindings", bindings.size(), "emissions", emissions, "ticks", duration);
            for (TimelineSound sound : sounds) {
                if (sound.at() == 0L) {
                    emitTimelineSound(sound, definition);
                } else {
                    schedule(sound.at(), () -> emitTimelineSound(sound, definition));
                }
            }
            if (duration <= 0L) {
                trace("timeline finished animation=" + definition.id() + " ticks=0");
                next.run();
                return;
            }
            schedule(duration, () -> {
                trace("timeline finished animation=" + definition.id() + " ticks=" + duration);
                next.run();
            });
        }

        private void emitTimelineSound(TimelineSound sound, AnimationDefinition definition) {
            event("sound", "key", sound.key(), "volume", sound.volume(), "pitch", sound.pitch(),
                    "timeline", definition.id());
            trace("timeline sound key=" + sound.key()
                    + " tick=" + sound.at()
                    + " volume=" + sound.volume()
                    + " pitch=" + sound.pitch());
        }

        private List<TimelineSound> timelineSounds(ActionStage stage, AnimationDefinition definition) {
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
                double volume = timelineSoundNumber(map, "volume", 1.0D, 0.0D, 10.0D, base + ".volume");
                double pitch = timelineSoundNumber(map, "pitch", 1.0D, 0.5D, 2.0D, base + ".pitch");
                sounds.add(new TimelineSound(at, keyText.toString().trim(), volume, pitch));
            }
            return List.copyOf(sounds);
        }

        private double timelineSoundNumber(Map<?, ?> map, String field, double fallback,
                                           double min, double max, String path) {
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

        private List<TimelineBinding> timelineBindings(ActionStage stage, ParticlePreset preset,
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
                ParticleParameter schema = preset.parameter(parameterName).orElseThrow(() ->
                        new AnimationException("PRESET_PARAMETER_UNKNOWN",
                                "预设 " + preset.id() + " 不支持参数 " + parameterName));
                if (schema.kind() == cc.wecraft.octant.api.animation.ParticleParameterKind.PARTICLE) {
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

        private void validateTimelineRanges(AnimationDefinition definition, List<TimelineBinding> bindings) {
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
                    double numeric = ((Number) timelineValue(binding.schema(),
                            binding.track().sample(tick))).doubleValue();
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

        private void particle(ActionStage stage) {
            String presetName = stage.string("preset", "").trim();
            int centers = targets.isEmpty() ? 1 : targets.size();
            if (!presetName.isEmpty()) {
                ParticlePreset preset = presets.find(presetName).orElseThrow(() -> new AnimationException(
                        "PRESET_UNKNOWN", "未知粒子预设：" + presetName));
                Map<String, Object> overrides = new LinkedHashMap<>();
                for (ParticleParameter parameter : preset.parameters()) {
                    if (stage.parameters().containsKey(parameter.name())) {
                        overrides.put(parameter.name(), stage.parameters().get(parameter.name()));
                    }
                }
                ResolvedParticlePreset resolved = presets.resolve(presetName, overrides);
                trace("particle preset=" + resolved.presetId()
                        + " shape=" + resolved.shape().key()
                        + " count=" + resolved.count());
                event("particle", "preset", resolved.presetId(), "shape", resolved.shape().key(),
                        "particle", resolved.particle(), "count", resolved.count(), "centers", centers);
                return;
            }
            String particleName = stage.string("particle", "flame");
            int count = Math.max(1, stage.integer("count", 12));
            double offset = stage.number("offset", 0.25D);
            double speed = stage.number("speed", 0.02D);
            double radius = stage.number("radius", 1.2D);
            String shape = "flame-ring".equalsIgnoreCase(presetName) ? "legacy-ring" : "raw";
            event("particle", "particle", particleName, "count", count, "offset", offset,
                    "speed", speed, "radius", radius, "shape", shape, "centers", centers);
        }

        private void sound(ActionStage stage) {
            event("sound", "key", stage.string("key", "entity.blaze.shoot"),
                    "volume", stage.number("volume", 1.0D), "pitch", stage.number("pitch", 1.0D));
        }

        private void message(ActionStage stage) {
            event("message", "text", render(stage.string("text", "")));
        }

        private void title(ActionStage stage) {
            String title = render(stage.string("title", stage.string("key", "")));
            String subtitle = render(stage.string("subtitle", ""));
            int fadeIn = (int) SimulationTicks.parse(stage.parameters().get("fade-in"), 10L);
            int stay = (int) SimulationTicks.parse(stage.parameters().get("stay"), 40L);
            int fadeOut = (int) SimulationTicks.parse(stage.parameters().get("fade-out"), 10L);
            event("title", "title", title, "subtitle", subtitle,
                    "fadeIn", fadeIn, "stay", stay, "fadeOut", fadeOut);
        }

        private void actionbar(ActionStage stage) {
            event("actionbar", "text", render(stage.string("text", stage.string("key", ""))));
        }

        private void command(ActionStage stage) {
            String command = stage.string("command", "")
                    .replace("{player}", caster.name)
                    .replace("{world}", request.world());
            event("command", "command", command);
        }

        private void giveItem(ActionStage stage) {
            event("give-item", "material", stage.string("material", "stone").toLowerCase(Locale.ROOT),
                    "amount", Math.max(1, stage.integer("amount", 1)), "checked", false);
        }

        private void takeItem(ActionStage stage) {
            event("take-item", "material", stage.string("material", "stone").toLowerCase(Locale.ROOT),
                    "amount", Math.max(1, stage.integer("amount", 1)), "checked", false);
        }

        private void teleport(ActionStage stage) {
            event("teleport", "mode", stage.string("mode", "to-caster").toLowerCase(Locale.ROOT),
                    "range", stage.number("range", 0.0D), "targets", targets.size());
        }

        private void spawnEntity(ActionStage stage) {
            event("spawn-entity", "type", stage.string("type", "armor_stand").toLowerCase(Locale.ROOT));
        }

        private void projectile(ActionStage stage) {
            event("projectile", "type", stage.string("type", "small_fireball").toLowerCase(Locale.ROOT),
                    "speed", stage.number("speed", 1.2D));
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
            int cap = Math.max(1, Math.min(target.maxTargets(), line.target().maxTargets()));
            List<DummyEntity> replacements = new ArrayList<>();
            if (cap >= 1) {
                for (DummyEntity dummy : pool) {
                    if (dummy.alive) {
                        replacements.add(dummy);
                        break;
                    }
                }
            }
            replaceTargets("ray", replacements);
        }

        private void selectArea(ActionStage stage) {
            int cap = Math.max(1, Math.min(
                    stage.integer("max-targets", line.target().maxTargets()),
                    line.target().maxTargets()));
            List<DummyEntity> replacements = new ArrayList<>();
            for (DummyEntity dummy : pool) {
                if (dummy.alive && replacements.size() < cap) {
                    replacements.add(dummy);
                }
            }
            replaceTargets("area", replacements);
        }

        private void replaceTargets(String source, List<DummyEntity> replacements) {
            targets.clear();
            targets.addAll(replacements);
            hits = targets.size();
            trace("targets now=" + hits);
            List<String> ids = new ArrayList<>(targets.size());
            for (DummyEntity target : targets) {
                ids.add(target.name);
            }
            event("targets", "source", source, "count", hits, "ids", ids);
        }

        private void repeat(ActionStage stage, Runnable next) {
            int times = Math.max(1, stage.integer("times", 1));
            long interval = SimulationTicks.parse(stage.parameters().get("interval"), 0L);
            event("repeat", "times", times, "interval", interval);
            runRepeat(stage.children(), times, interval, 0, next);
        }

        private void runRepeat(List<ActionStage> children, int times, long interval, int iteration, Runnable next) {
            if (stopped()) {
                return;
            }
            if (iteration >= times) {
                next.run();
                return;
            }
            runSequence(children, 0, () -> {
                if (stopped()) {
                    return;
                }
                if (iteration + 1 >= times) {
                    next.run();
                } else if (interval > 0L) {
                    schedule(interval, () -> runRepeat(children, times, interval, iteration + 1, next));
                } else {
                    runRepeat(children, times, interval, iteration + 1, next);
                }
            });
        }

        private void requireStage(ActionStage stage, Runnable next) {
            String condition = stage.string("condition", "").trim();
            String reason = expressions.failureReason(
                    stage, caster, targets, contextVariables, runtimeVariables,
                    energyRemaining, request.world(), request.trigger());
            if (reason == null) {
                trace("require ok: " + condition);
                event("require", "condition", condition, "ok", true);
                next.run();
                return;
            }
            trace("require blocked: " + condition);
            event("require", "condition", condition, "ok", false, "message", reason);
            trace("aborted REQUIREMENT_NOT_MET " + reason);
            event("fail", "failure", ActionFailure.REQUIREMENT_NOT_MET.name(), "message", reason);
            failure = ActionFailure.REQUIREMENT_NOT_MET;
            message = reason;
            queue.clear();
        }

        private void conditionStage(ActionStage stage, Runnable next) {
            String expression = stage.string("condition", "").trim();
            if (expression.isEmpty()) {
                throw new ExpressionException("SCRIPT_SYNTAX", 0, "condition 阶段缺少 condition");
            }
            boolean matched = expressions.test(
                    expression, caster, targets, contextVariables, runtimeVariables,
                    energyRemaining, request.world(), request.trigger());
            trace("condition " + (matched ? "true" : "false") + ": " + expression);
            event("condition", "condition", expression, "result", matched);
            runSequence(matched ? stage.children() : stage.elseChildren(), 0, next);
        }

        private void setVarStage(ActionStage stage, Runnable next) {
            String name = stage.string("name", "").trim();
            String source = stage.string("value", "").trim();
            if (name.isEmpty()) {
                throw new ExpressionException("SCRIPT_SYNTAX", 0, "set-var 阶段缺少 name");
            }
            if (source.isEmpty()) {
                throw new ExpressionException("SCRIPT_SYNTAX", 0, "set-var 阶段缺少 value");
            }
            if (!expressions.writable(name)) {
                throw new ExpressionException("SCRIPT_ARGUMENT", 0,
                        "set-var 目标变量不可写：" + name + "（必须在白名单内且不能是只读内置变量）");
            }
            ExpressionValue value = expressions.evaluate(
                    source, caster, targets, contextVariables, runtimeVariables,
                    energyRemaining, request.world(), request.trigger());
            Object raw = value.raw();
            runtimeVariables.put(name, raw);
            String shown = formatValue(raw);
            trace("set-var " + name + "=" + shortText(shown));
            event("set-var", "name", name, "value", raw);
            next.run();
        }

        private void finish() {
            finished = true;
        }

        // ------------------------------------------------------------ scheduling / sampling

        private void schedule(long delayTicks, Runnable action) {
            if (delayTicks <= 0L) {
                action.run();
                return;
            }
            queue.add(new ScheduledTask(currentTick + delayTicks, sequence++, action));
        }

        private void recordSample(long tick) {
            List<SimulationResult.TargetState> states = new ArrayList<>(targets.size());
            for (DummyEntity target : targets) {
                states.add(state(target));
            }
            SimulationResult.TimelineSample sample = new SimulationResult.TimelineSample(
                    tick, energyRemaining, caster.health, states, tickEvents, scopeVariables());
            if (!timeline.isEmpty() && timeline.get(timeline.size() - 1).tick() == tick) {
                timeline.set(timeline.size() - 1, sample);
            } else {
                timeline.add(sample);
            }
            tickEvents = new ArrayList<>();
            tickTouched = false;
        }

        private void event(String type, Object... pairs) {
            Map<String, Object> data = new LinkedHashMap<>();
            for (int index = 0; index + 1 < pairs.length; index += 2) {
                data.put(String.valueOf(pairs[index]), pairs[index + 1]);
            }
            tickEvents.add(new SimulationResult.SimEvent(type, data));
            tickTouched = true;
        }

        private SimulationResult.TargetState state(DummyEntity entity) {
            return new SimulationResult.TargetState(entity.name, entity.health, entity.maxHealth, entity.alive);
        }

        private void trace(String text) {
            if (trace.size() < MAX_TRACE) {
                trace.add(text);
            }
        }

        // ------------------------------------------------------------ formatting helpers

        private Map<String, Object> scopeVariables() {
            Map<String, Object> scope = new LinkedHashMap<>(contextVariables);
            scope.putAll(runtimeVariables);
            return scope;
        }

        private String render(String raw) {
            String value = raw == null ? "" : raw;
            Map<String, String> placeholders = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : scopeVariables().entrySet()) {
                placeholders.put(entry.getKey(), formatValue(entry.getValue()));
            }
            placeholders.put("player", caster.name);
            placeholders.put("world", request.world());
            String targetText = "";
            if (!targets.isEmpty()) {
                DummyEntity primary = targets.get(0);
                targetText = primary == caster ? caster.name : primary.type.toUpperCase(Locale.ROOT);
            }
            placeholders.put("target", targetText);
            for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                value = value.replace("{" + entry.getKey() + "}", entry.getValue() == null ? "" : entry.getValue());
            }
            return value;
        }

        private static String formatValue(Object raw) {
            if (raw == null) {
                return "";
            }
            if (raw instanceof Double number) {
                double rounded = Math.rint(number * 1_000_000.0D) / 1_000_000.0D;
                if (rounded == Math.rint(rounded) && Math.abs(rounded) < 1.0e15D) {
                    return Long.toString((long) rounded);
                }
                return Double.toString(rounded);
            }
            if (raw instanceof Number number) {
                return formatValue(number.doubleValue());
            }
            if (raw instanceof List<?> list) {
                StringBuilder out = new StringBuilder();
                for (int index = 0; index < list.size(); index++) {
                    if (index > 0) {
                        out.append(", ");
                    }
                    out.append(formatValue(list.get(index)));
                }
                return out.toString();
            }
            return String.valueOf(raw);
        }

        private static String shortText(String text) {
            if (text == null) {
                return "";
            }
            return text.length() <= 120 ? text : text.substring(0, 117) + "...";
        }

        private static String shortMessage(Throwable error) {
            String detail = error instanceof ExpressionException expression
                    ? expression.format()
                    : error.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = error.getClass().getSimpleName();
            }
            return shortText(detail);
        }
    }

    private record ScheduledTask(long tick, long sequence, Runnable action) {
    }

    /** 与运行时 ActionTicks 一致的时长解析：tick / 500ms / 1s / 2m。 */
    private static final class SimulationTicks {

        private SimulationTicks() {
        }

        static long parse(Object raw, long fallback) {
            if (raw == null) {
                return fallback;
            }
            if (raw instanceof Number number) {
                return Math.max(0L, Math.round(number.doubleValue()));
            }
            String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
            if (text.isEmpty()) {
                return fallback;
            }
            try {
                if (text.endsWith("ms")) {
                    return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 2)) / 50.0D));
                }
                if (text.endsWith("t")) {
                    return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1))));
                }
                if (text.endsWith("s")) {
                    return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 20.0D));
                }
                if (text.endsWith("m")) {
                    return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 1200.0D));
                }
                return Math.max(0L, Math.round(Double.parseDouble(text)));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
    }
}
