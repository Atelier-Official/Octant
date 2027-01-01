package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.StageDescriptor;
import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.internal.animation.AnimationConflictPolicy;
import cc.wecraft.octant.internal.animation.SimpleAnimationService;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;
import cc.wecraft.octant.internal.text.PlainTextService;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * timeline 阶段：第 24 个内置阶段；把非循环时间线逐帧绑定到粒子预设数值参数，
 * 阻塞管线至末帧，支持 every 节流、整数四舍五入、取消停播与失败语义。
 */
class TimelineBindingStageTest {

    private static final StageCatalog CATALOG = new StageCatalog();
    private static final ActionCompilerSupport COMPILER =
            new ActionCompilerSupport(CATALOG, ActionLimits.defaults());
    private static final PlainTextService TEXT = new PlainTextService();

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static Map<String, Object> timelineStage(Object params) {
        return map("timeline", params);
    }

    private static Map<String, Object> messageStage(String text) {
        return map("message", map("text", text));
    }

    private static ActionLine compile(Object... stages) {
        Map<String, Object> document = map("pipeline", List.of(stages));
        return COMPILER.compile(new ActionDefinition("demo/timeline-test", "", "test.yml", document));
    }

    private static List<ActionDiagnostic> diagnose(Object... stages) {
        Map<String, Object> document = map("pipeline", List.of(stages));
        return COMPILER.diagnose(new ActionDefinition("demo/timeline-test", "", "test.yml", document));
    }

    private static List<String> codes(List<ActionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ActionDiagnostic::code).toList();
    }

    // ── 阶段目录与编译期诊断 ────────────────────────────────────────────────

    @Test
    void stageCatalogRegistersTimelineAsTwentyFourthBuiltin() {
        assertEquals(24, CATALOG.descriptors().size());
        assertTrue(CATALOG.supports("timeline"));
        assertFalse(CATALOG.custom("timeline"));
        StageDescriptor descriptor = CATALOG.find("timeline");
        assertNotNull(descriptor);
        assertEquals("timeline", descriptor.type());
        assertEquals("main", descriptor.threadModel());
        assertEquals(java.util.Set.of("animation", "preset"), descriptor.requiredParameters());
    }

    @Test
    void missingAnimationOrPresetReportsAct002() {
        List<ActionDiagnostic> noAnimation = diagnose(timelineStage(map("preset", "flame-ring")));
        assertEquals(List.of("ACT002"), codes(noAnimation));
        assertEquals("pipeline[0].timeline.animation", noAnimation.get(0).path());

        List<ActionDiagnostic> noPreset = diagnose(timelineStage(map("animation", "probe")));
        assertEquals(List.of("ACT002"), codes(noPreset));
        assertEquals("pipeline[0].timeline.preset", noPreset.get(0).path());
    }

    @Test
    void compilesTimelineWithBindingsAndEvery() {
        ActionLine line = compile(
                timelineStage(map("animation", "probe", "preset", "flame-ring",
                        "every", 2, "bindings", map("radius", "radius", "count", "count"))),
                messageStage("done"));
        assertEquals(2, line.stages().size());
        assertEquals("timeline", line.stages().get(0).type());
        assertEquals(2, line.stages().get(0).integer("every", 1));
        @SuppressWarnings("unchecked")
        Map<String, Object> bindings = (Map<String, Object>) line.stages().get(0).parameters().get("bindings");
        assertEquals("radius", bindings.get("radius"));
        assertEquals("count", bindings.get("count"));
    }

    @Test
    void invalidBindingsAndEveryReportAct003() {
        List<ActionDiagnostic> nonMap = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "bindings", List.of("radius"))));
        assertEquals(List.of("ACT003"), codes(nonMap));
        assertEquals("pipeline[0].timeline.bindings", nonMap.get(0).path());

        List<ActionDiagnostic> blankTrack = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "bindings", map("radius", " "))));
        assertEquals(List.of("ACT003"), codes(blankTrack));
        assertEquals("pipeline[0].timeline.bindings.radius", blankTrack.get(0).path());

        List<ActionDiagnostic> badKey = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "bindings", map("bad key", "radius"))));
        assertEquals(List.of("ACT003"), codes(badKey));

        for (Object every : List.of(0, -1, 1.5D, "2", 72001)) {
            List<ActionDiagnostic> diagnostics = diagnose(timelineStage(map(
                    "animation", "probe", "preset", "flame-ring", "every", every)));
            assertEquals(List.of("ACT003"), codes(diagnostics), "every=" + every);
            assertEquals("pipeline[0].timeline.every", diagnostics.get(0).path());
        }
    }

    @Test
    void timelineRejectsChildrenLikeOtherLeafStages() {
        Map<String, Object> stage = timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "pipeline", List.of(messageStage("child"))));
        List<ActionDiagnostic> diagnostics = diagnose(stage);
        assertEquals(List.of("ACT012"), codes(diagnostics));
        assertEquals("pipeline[0]", diagnostics.get(0).path());
    }

    // ── 运行期：逐帧绑定、节流、阻塞续接、取消与失败 ─────────────────────────

    @Test
    void timelineEmitsBoundPresetFramesAndBlocksUntilFinished() {
        Harness harness = new Harness();
        ActionLine line = compile(
                timelineStage(map("animation", "probe", "preset", "flame-ring",
                        "every", 2, "bindings", map("radius", "radius", "count", "count"))),
                messageStage("timeline-done"));
        ActionExecution execution = harness.start(line);

        ActionResult initial = execution.result();
        assertTrue(initial.success());
        assertTrue(initial.scheduled());
        assertTrue(harness.spawns.size() == 2, "tick 0 emits count=2 ring particles");
        assertTrue(harness.messages.isEmpty(), "pipeline must wait for timeline completion");
        assertTrue(execution.result().trace().stream().anyMatch(l -> l.contains(
                "timeline animation=octant:probe preset=octant:flame-ring bindings=2 every=2 ticks=4")));
        assertFalse(execution.result().trace().stream().anyMatch(l -> l.contains("stage#2 message")));

        harness.scheduler.advance(3L);
        assertTrue(harness.messages.isEmpty(), "still pending before final tick");
        assertEquals(5, harness.spawns.size(), "tick 2 emits count=3");
        assertFalse(execution.isDone());

        harness.scheduler.advance(1L);
        assertEquals(9, harness.spawns.size(), "final tick 4 always emits count=4");
        assertEquals(List.of("timeline-done"), harness.messages);
        assertTrue(execution.isDone());
        ActionResult done = execution.result();
        assertTrue(done.success());
        assertFalse(done.scheduled());
        assertTrue(done.trace().stream().anyMatch(l -> l.equals("timeline finished animation=octant:probe ticks=4")));
        assertTrue(done.trace().stream().anyMatch(l -> l.contains("stage#2 message")));
        assertTrue(harness.animations.active().isEmpty());

        // 三次发射（tick 0/2/4）的环半径分别绑定为 1.0 / 2.0 / 3.0，计数分别 2 / 3 / 4
        double centerX = 0.5D;
        double centerZ = 0.5D;
        List<Double> expectedRadii = List.of(1.0D, 1.0D, 2.0D, 2.0D, 2.0D, 3.0D, 3.0D, 3.0D, 3.0D);
        assertEquals(expectedRadii.size(), harness.spawns.size());
        for (int index = 0; index < harness.spawns.size(); index++) {
            SpawnCall spawn = harness.spawns.get(index);
            assertEquals(Particle.FLAME, spawn.particle);
            assertEquals(1, spawn.count);
            double dx = spawn.location.getX() - centerX;
            double dz = spawn.location.getZ() - centerZ;
            double distance = Math.sqrt(dx * dx + dz * dz);
            assertEquals(expectedRadii.get(index), distance, 1.0e-6D, "spawn#" + index);
            assertEquals(65.0D, spawn.location.getY(), 1.0e-6D, "center + 1 block");
        }
    }

    @Test
    void defaultEveryEmitsEveryFrameAndFinalFrameAlwaysEmits() {
        Harness harness = new Harness();
        ActionLine line = compile(timelineStage(map(
                "animation", "probe", "preset", "flame-burst", "every", 3,
                "bindings", map("radius", "radius"))));
        harness.start(line);
        // flame-burst 默认 count=32（POINT 单次调用）；tick 0/3(对齐)/4(末帧强制)
        harness.scheduler.advance(4L);
        assertEquals(3, harness.spawns.size());
        for (SpawnCall spawn : harness.spawns) {
            assertEquals(Particle.FLAME, spawn.particle);
            assertEquals(32, spawn.count);
            assertEquals(0.5D, spawn.location.getX(), 1.0e-9D);
        }
        assertEquals(1.0D, harness.spawns.get(0).offsetX, 1.0e-9D);
        assertEquals(2.5D, harness.spawns.get(1).offsetX, 1.0e-9D);
        assertEquals(3.0D, harness.spawns.get(2).offsetX, 1.0e-9D);
    }

    @Test
    void cancelStopsTimelineAndNeverResumesPipeline() {
        Harness harness = new Harness();
        ActionLine line = compile(
                timelineStage(map("animation", "probe", "preset", "flame-ring",
                        "bindings", map("radius", "radius"))),
                messageStage("must-not-send"));
        ActionExecution execution = harness.start(line);
        int afterStart = harness.spawns.size();
        assertTrue(afterStart > 0);
        assertFalse(harness.animations.active().isEmpty());

        harness.scheduler.advance(1L);
        execution.cancel();
        assertTrue(execution.result().failure() == ActionFailure.CANCELLED);
        assertTrue(harness.animations.active().isEmpty(), "cancel stops animation handle");
        int afterCancel = harness.spawns.size();
        harness.scheduler.advance(10L);
        assertEquals(afterCancel, harness.spawns.size());
        assertTrue(harness.messages.isEmpty());
        assertTrue(execution.isDone());
    }

    @Test
    void loopOrUnknownAnimationFailsStageAndHonoursContinueOnError() {
        Harness harness = new Harness();
        ActionLine loopLine = compile(timelineStage(map("animation", "loop", "preset", "flame-ring")));
        ActionResult loop = harness.start(loopLine).result();
        assertFalse(loop.success());
        assertEquals(ActionFailure.STAGE_FAILED, loop.failure());
        assertTrue(loop.message().contains("非循环时间线"), loop.message());

        ActionLine unknownLine = compile(timelineStage(map("animation", "missing", "preset", "flame-ring")));
        ActionResult unknown = harness.start(unknownLine).result();
        assertFalse(unknown.success());
        assertTrue(unknown.message().contains("未知时间线"), unknown.message());

        ActionLine unknownPreset = compile(timelineStage(map("animation", "probe", "preset", "missing")));
        ActionResult presetResult = harness.start(unknownPreset).result();
        assertFalse(presetResult.success());
        assertTrue(presetResult.message().contains("未知粒子预设"), presetResult.message());

        ActionLine ignoredLine = compile(
                map("timeline", map("animation", "loop", "preset", "flame-ring"), "continue-on-error", true),
                messageStage("after-ignored"));
        ActionResult ignored = harness.start(ignoredLine).result();
        assertTrue(ignored.success());
        assertEquals(List.of("after-ignored"), harness.messages);
        assertTrue(ignored.trace().stream().anyMatch(l -> l.contains("timeline failed (ignored)")));
        assertTrue(harness.animations.active().isEmpty());
    }

    @Test
    void invalidBindingParameterTrackParticleOrRangeFailsBeforePlayback() {
        Harness harness = new Harness();
        ActionLine unknownParam = compile(timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "bindings", map("turns", "radius"))));
        ActionResult unknownParamResult = harness.start(unknownParam).result();
        assertFalse(unknownParamResult.success());
        assertTrue(unknownParamResult.message().contains("不支持参数"), unknownParamResult.message());

        ActionLine missingTrack = compile(timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "bindings", map("radius", "missing_track"))));
        ActionResult missingTrackResult = harness.start(missingTrack).result();
        assertFalse(missingTrackResult.success());
        assertTrue(missingTrackResult.message().contains("没有轨道"), missingTrackResult.message());

        ActionLine particleParam = compile(timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "bindings", map("particle", "radius"))));
        ActionResult particleResult = harness.start(particleParam).result();
        assertFalse(particleResult.success());
        assertTrue(particleResult.message().contains("不能绑定"), particleResult.message());

        ActionLine overflow = compile(timelineStage(map(
                "animation", "overflow", "preset", "flame-ring",
                "bindings", map("radius", "radius"))));
        ActionResult overflowResult = harness.start(overflow).result();
        assertFalse(overflowResult.success());
        assertTrue(overflowResult.message().contains("必须在"), overflowResult.message());

        assertTrue(harness.spawns.isEmpty(), "setup failures happen before playback");
        assertTrue(harness.animations.active().isEmpty());
    }

    @Test
    void missingServicesFailTimelineStageWithClearReason() {
        Harness harness = new Harness();
        ActionLine line = compile(timelineStage(map("animation", "probe", "preset", "flame-ring")));
        ActionExecution noAnimation = new ActionExecution(
                harness.scheduler, TEXT, new TargetResolver(), Map.of(),
                line, harness.context(), harness.player, List.of(), 0, null, null,
                () -> harness.presets, () -> null);
        noAnimation.start();
        assertFalse(noAnimation.result().success());
        assertTrue(noAnimation.result().message().contains("animation 模块未启用"),
                noAnimation.result().message());

        ActionExecution noPresets = new ActionExecution(
                harness.scheduler, TEXT, new TargetResolver(), Map.of(),
                line, harness.context(), harness.player, List.of(), 0, null, null,
                () -> null, () -> harness.animations);
        noPresets.start();
        assertFalse(noPresets.result().success());
        assertTrue(noPresets.result().message().contains("animation 模块未启用"),
                noPresets.result().message());
    }

    @Test
    void timelineSoundsPlayAtCueTicksEvenBetweenParticleEmissions() {
        Harness harness = new Harness();
        ActionLine line = compile(
                timelineStage(map("animation", "probe", "preset", "flame-ring",
                        "every", 4, "bindings", map("radius", "radius"),
                        "sounds", List.of(
                                map("at", 0, "key", "entity.blaze.shoot", "volume", 0.5D, "pitch", 1.2D),
                                map("at", 2, "key", "block.anvil.land")))),
                messageStage("timeline-sound-done"));
        ActionExecution execution = harness.start(line);

        assertTrue(execution.result().success());
        assertTrue(execution.result().scheduled());
        assertEquals(1, harness.sounds.size(), "tick 0 cue fires synchronously");
        SoundCall first = harness.sounds.get(0);
        assertEquals("entity.blaze.shoot", first.key());
        assertEquals(0.5F, first.volume(), 1.0e-4F);
        assertEquals(1.2F, first.pitch(), 1.0e-4F);
        assertEquals(65.0D, first.location().getY(), 1.0e-6D, "sound plays at timeline center");
        assertTrue(execution.result().trace().contains(
                "timeline animation=octant:probe preset=octant:flame-ring bindings=1 every=4 ticks=4 sounds=2"));
        assertTrue(execution.result().trace().contains(
                "timeline sound key=entity.blaze.shoot tick=0 volume=0.5 pitch=1.2 centers=1"));

        int afterStartSpawns = harness.spawns.size();
        assertTrue(afterStartSpawns > 0);
        harness.scheduler.advance(1L);
        assertEquals(1, harness.sounds.size(), "no cue at tick 1");
        assertEquals(afterStartSpawns, harness.spawns.size(), "every=4 emits only at tick 0 for now");
        assertTrue(harness.messages.isEmpty());

        harness.scheduler.advance(1L);
        assertEquals(2, harness.sounds.size(), "cue at tick 2 is independent from every=4");
        SoundCall second = harness.sounds.get(1);
        assertEquals("block.anvil.land", second.key());
        assertEquals(1.0F, second.volume(), 1.0e-4F, "volume defaults to 1.0");
        assertEquals(1.0F, second.pitch(), 1.0e-4F, "pitch defaults to 1.0");
        assertEquals(afterStartSpawns, harness.spawns.size(), "tick 2 does not emit particles when every=4");
        assertTrue(harness.messages.isEmpty());

        harness.scheduler.advance(2L);
        assertEquals(2, harness.sounds.size(), "no cue at tick 4");
        assertTrue(harness.spawns.size() > afterStartSpawns, "final tick 4 always emits");
        assertEquals(List.of("timeline-sound-done"), harness.messages);
        assertTrue(execution.isDone());
        assertTrue(execution.result().success());
        assertTrue(harness.animations.active().isEmpty());
    }

    @Test
    void invalidTimelineSoundDeclarationsReportDiagnostics() {
        List<ActionDiagnostic> nonList = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "sounds", "entity.blaze.shoot")));
        assertEquals(List.of("ACT003"), codes(nonList));
        assertEquals("pipeline[0].timeline.sounds", nonList.get(0).path());

        List<ActionDiagnostic> nonMap = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "sounds", List.of("x"))));
        assertEquals(List.of("ACT003"), codes(nonMap));
        assertEquals("pipeline[0].timeline.sounds[0]", nonMap.get(0).path());

        List<ActionDiagnostic> missingKey = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "sounds", List.of(map("at", 0)))));
        assertEquals(List.of("ACT002"), codes(missingKey));
        assertEquals("pipeline[0].timeline.sounds[0].key", missingKey.get(0).path());

        List<ActionDiagnostic> missingAt = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring", "sounds", List.of(map("key", "x")))));
        assertEquals(List.of("ACT002"), codes(missingAt));
        assertEquals("pipeline[0].timeline.sounds[0].at", missingAt.get(0).path());

        for (Object at : List.of(1.5D, -1, 72001, "0")) {
            List<ActionDiagnostic> diagnostics = diagnose(timelineStage(map(
                    "animation", "probe", "preset", "flame-ring",
                    "sounds", List.of(map("at", at, "key", "x")))));
            assertEquals(List.of("ACT003"), codes(diagnostics), "at=" + at);
            assertEquals("pipeline[0].timeline.sounds[0].at", diagnostics.get(0).path());
        }

        List<ActionDiagnostic> blankKey = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "sounds", List.of(map("at", 0, "key", " ")))));
        assertEquals(List.of("ACT003"), codes(blankKey));
        assertEquals("pipeline[0].timeline.sounds[0].key", blankKey.get(0).path());

        for (Map.Entry<String, Object> bad : List.<Map.Entry<String, Object>>of(
                Map.entry("volume", 10.5D), Map.entry("pitch", 0.4D))) {
            List<ActionDiagnostic> diagnostics = diagnose(timelineStage(map(
                    "animation", "probe", "preset", "flame-ring",
                    "sounds", List.of(map("at", 0, "key", "x", bad.getKey(), bad.getValue())))));
            assertEquals(List.of("ACT003"), codes(diagnostics), bad.getKey());
            assertEquals("pipeline[0].timeline.sounds[0]." + bad.getKey(), diagnostics.get(0).path());
        }

        List<ActionDiagnostic> unknownField = diagnose(timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "sounds", List.of(map("at", 0, "key", "x", "sound", "y")))));
        assertEquals(List.of("ACT003"), codes(unknownField));
        assertEquals("pipeline[0].timeline.sounds[0].sound", unknownField.get(0).path());
    }

    @Test
    void timelineSoundBeyondDurationFailsBeforePlayback() {
        Harness harness = new Harness();
        ActionLine line = compile(timelineStage(map(
                "animation", "probe", "preset", "flame-ring",
                "sounds", List.of(map("at", 5, "key", "entity.blaze.shoot")))));
        ActionResult result = harness.start(line).result();
        assertFalse(result.success());
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertTrue(result.message().contains("不能超过时间线时长 4 tick"), result.message());
        assertTrue(harness.spawns.isEmpty(), "sound setup fails before first particle emission");
        assertTrue(harness.sounds.isEmpty());
        assertTrue(harness.animations.active().isEmpty());
    }

    // ── 测试替身 ─────────────────────────────────────────────────────────────

    private record SoundCall(Location location, String key, float volume, float pitch) {
    }

    private record SpawnCall(Particle particle, Location location, int count, double offsetX) {
    }

    private static final class Harness {
        final Scheduler scheduler = new Scheduler();
        final List<SpawnCall> spawns = new ArrayList<>();
        final List<SoundCall> sounds = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        final SimpleParticlePresetService presets =
                new SimpleParticlePresetService(AnimationLimits.defaults());
        final SimpleAnimationService animations;
        final World world;
        final Player player;
        final UUID casterId = UUID.fromString("00000000-0000-0000-0000-000000000042");
        final Location casterLocation;

        Harness() {
            animations = new SimpleAnimationService(
                    scheduler, AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE);
            animations.register(new AnimationDefinition("octant:probe", 4L, false, 10, List.of(
                    new AnimationTrack("radius", List.of(
                            new AnimationKeyframe(0L, 1.0D), new AnimationKeyframe(4L, 3.0D))),
                    new AnimationTrack("count", List.of(
                            new AnimationKeyframe(0L, 2.0D), new AnimationKeyframe(4L, 4.0D))))));
            animations.register(new AnimationDefinition("octant:loop", 2L, true, 0, List.of(
                    new AnimationTrack("radius", List.of(
                            new AnimationKeyframe(0L, 1.0D), new AnimationKeyframe(2L, 2.0D))))));
            animations.register(new AnimationDefinition("octant:overflow", 2L, false, 0, List.of(
                    new AnimationTrack("radius", List.of(
                            new AnimationKeyframe(0L, 0.0D), new AnimationKeyframe(2L, 20.0D))))));
            world = (World) Proxy.newProxyInstance(
                    World.class.getClassLoader(), new Class<?>[]{World.class},
                    (self, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectMethod(self, method);
                        }
                        if ("getName".equals(method.getName())) {
                            return "world";
                        }
                        if ("spawnParticle".equals(method.getName()) && args != null && args.length >= 3) {
                            spawns.add(new SpawnCall(
                                    (Particle) args[0],
                                    (Location) args[1],
                                    ((Number) args[2]).intValue(),
                                    args.length >= 7 ? ((Number) args[3]).doubleValue() : 0.0D));
                            return null;
                        }
                        if ("playSound".equals(method.getName()) && args != null && args.length == 4
                                && args[0] instanceof Location soundLocation
                                && args[1] instanceof String soundKey) {
                            sounds.add(new SoundCall(soundLocation,
                                    soundKey,
                                    ((Number) args[2]).floatValue(),
                                    ((Number) args[3]).floatValue()));
                            return null;
                        }
                        return defaultValue(method.getReturnType());
                    });
            casterLocation = new Location(world, 0.5D, 64.0D, 0.5D);
            player = (Player) Proxy.newProxyInstance(
                    Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (self, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectMethod(self, method);
                        }
                        switch (method.getName()) {
                            case "getUniqueId":
                                return casterId;
                            case "getName":
                                return "TimelineTester";
                            case "getWorld":
                                return world;
                            case "getLocation":
                                return casterLocation.clone();
                            case "isValid":
                            case "isOnline":
                                return true;
                            case "sendMessage":
                                if (args != null && args.length >= 1 && args[0] instanceof String text) {
                                    messages.add(text);
                                }
                                return null;
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    });
        }

        ActionContext context() {
            return new ActionContext(casterId, null, "world", "probe", Map.of(), Map.of());
        }

        ActionExecution start(ActionLine line) {
            ActionExecution execution = new ActionExecution(
                    scheduler, TEXT, new TargetResolver(), Map.of(),
                    line, context(), player, List.of(), 0, null, null,
                    () -> presets, () -> animations);
            execution.start();
            return execution;
        }

        private static Object objectMethod(Object proxy, java.lang.reflect.Method method) {
            switch (method.getName()) {
                case "toString":
                    return "TimelineTestDouble";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return false;
                default:
                    return null;
            }
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) {
                return null;
            }
            if (type == boolean.class) {
                return false;
            }
            if (type == char.class) {
                return '\0';
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == float.class) {
                return 0.0F;
            }
            if (type == double.class) {
                return 0.0D;
            }
            return null;
        }
    }

    /** 与真实服务端一致的最小确定性调度器：advance(n) 按 tick 推进，周期任务按周期触发。 */
    private static final class Scheduler implements OctantScheduler {
        private long now;
        private final List<Scheduled> tasks = new ArrayList<>();

        @Override
        public OctantTask sync(Runnable task) {
            task.run();
            return new Done();
        }

        @Override
        public OctantTask async(Runnable task) {
            task.run();
            return new Done();
        }

        @Override
        public OctantTask delay(long delayTicks, Runnable task) {
            if (delayTicks < 0L) {
                throw new IllegalArgumentException("delayTicks must be >= 0");
            }
            Scheduled scheduled = new Scheduled(now + delayTicks, 0L, task, false);
            tasks.add(scheduled);
            return scheduled;
        }

        @Override
        public OctantTask timer(long delayTicks, long periodTicks, Runnable task) {
            if (delayTicks < 0L || periodTicks <= 0L) {
                throw new IllegalArgumentException("invalid timer arguments");
            }
            Scheduled scheduled = new Scheduled(now + delayTicks, periodTicks, task, true);
            tasks.add(scheduled);
            return scheduled;
        }

        @Override
        public void cancelAll() {
            for (Scheduled task : tasks) {
                task.cancel();
            }
            tasks.clear();
        }

        void advance(long ticks) {
            for (long step = 0L; step < ticks; step++) {
                now++;
                List<Scheduled> due = new ArrayList<>();
                for (Scheduled task : tasks) {
                    if (!task.isDone() && task.nextRun <= now) {
                        due.add(task);
                    }
                }
                for (Scheduled task : due) {
                    if (task.isDone()) {
                        continue;
                    }
                    if (task.periodic) {
                        task.nextRun += task.period;
                    } else {
                        task.done = true;
                    }
                    task.runnable.run();
                }
                tasks.removeIf(OctantTask::isDone);
            }
        }

        private static final class Scheduled implements OctantTask {
            private long nextRun;
            private final long period;
            private final Runnable runnable;
            private final boolean periodic;
            private boolean cancelled;
            private boolean done;

            private Scheduled(long nextRun, long period, Runnable runnable, boolean periodic) {
                this.nextRun = nextRun;
                this.period = period;
                this.runnable = runnable;
                this.periodic = periodic;
            }

            @Override
            public void cancel() {
                cancelled = true;
            }

            @Override
            public boolean isCancelled() {
                return cancelled;
            }

            @Override
            public boolean isDone() {
                return cancelled || done;
            }
        }

        private static final class Done implements OctantTask {
            @Override
            public void cancel() {
            }

            @Override
            public boolean isCancelled() {
                return false;
            }

            @Override
            public boolean isDone() {
                return true;
            }
        }
    }
}
