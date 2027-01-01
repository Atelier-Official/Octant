package cc.wecraft.octant.cli;

import cc.wecraft.octant.cli.simulate.SimulationEngine;
import cc.wecraft.octant.cli.simulate.SimulationRequest;
import cc.wecraft.octant.cli.simulate.SimulationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** timeline 阶段的离线 lint 与模拟器口径。 */
class TimelineLintAndSimulationTest {

    private static final String VALID_SKILL = """
            schema-version: 1
            module: action
            namespace: timeline

            skills:
              cast:
                trigger:
                  type: right-click
                  item: minecraft:stick
                target:
                  type: self
                pipeline:
                  - timeline:
                      animation: pulse
                      preset: frost-ring
                      every: 2
                      bindings:
                        radius: radius
                  - message:
                      text: "时间线结束"
            """;

    private static final String SOUND_SKILL = """
            schema-version: 1
            module: action
            namespace: timelinesound

            skills:
              cast:
                trigger:
                  type: right-click
                  item: minecraft:stick
                target:
                  type: self
                pipeline:
                  - timeline:
                      animation: pulse
                      preset: frost-ring
                      every: 2
                      sounds:
                        - at: 0
                          key: entity.blaze.shoot
                          volume: 0.5
                          pitch: 1.2
                        - at: 3
                          key: block.anvil.land
                  - message:
                      text: "音效结束"
            """;

    private static final String EXTRA_ANIMATIONS = """
            schema-version: 1
            module: animation

            animations:
              pulse:
                duration-ticks: 4
                loop: false
                tracks:
                  radius:
                    - tick: 0
                      value: 1.0
                    - tick: 4
                      value: 3.0
              overflow:
                duration-ticks: 4
                loop: false
                tracks:
                  countdown:
                    - tick: 0
                      value: 0
                    - tick: 4
                      value: 4
            """;

    private static void writeSkill(Path root, String fileName, String yaml) throws IOException {
        Path skills = root.resolve("action").resolve("skills");
        Files.createDirectories(skills);
        Files.writeString(skills.resolve(fileName), yaml);
    }

    private static void writeAnimations(Path root, String yaml) throws IOException {
        Path animations = root.resolve("animations");
        Files.createDirectories(animations);
        Files.writeString(animations.resolve("extra.yml"), yaml);
    }

    @Test
    void validTimelineLintsCleanAndCountsPresetReference(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("workspace"));
        writeSkill(root, "timeline.yml", VALID_SKILL);
        writeAnimations(root, EXTRA_ANIMATIONS);

        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
        LintReport report = analysis.report();
        assertEquals(0, report.errorCount(), () -> report.formatText(false, "test"));
        assertEquals(0, report.warningCount(), () -> report.formatText(false, "test"));
        assertNotNull(analysis.compiledSkills().get("timeline/cast"));
    }

    @Test
    void invalidTimelineReferencesAndBindingsReportStableCodes(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("workspace"));
        writeAnimations(root, EXTRA_ANIMATIONS);
        writeSkill(root, "bad-timeline.yml", """
                schema-version: 1
                module: action
                namespace: badtl

                skills:
                  loop_anim:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline: { animation: ember_loop, preset: frost-ring }
                  unknown_anim:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline: { animation: missing_anim, preset: frost-ring }
                  unknown_preset:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline: { animation: ember_cast, preset: missing-preset }
                  unknown_param:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: ember_cast
                          preset: frost-ring
                          bindings: { nope: radius }
                  particle_param:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: ember_cast
                          preset: frost-ring
                          bindings: { particle: radius }
                  unknown_track:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: ember_cast
                          preset: frost-ring
                          bindings: { radius: nope }
                  range:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: overflow
                          preset: frost-ring
                          bindings: { count: countdown }
                """);

        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
        LintReport report = analysis.report();
        String text = report.formatText(false, "test");
        assertIssue(report, "ANIMATION_UNKNOWN", "skills.unknown_anim.pipeline[0].timeline.animation");
        assertIssue(report, "LINT_INVALID_VALUE", "skills.loop_anim.pipeline[0].timeline.animation");
        assertIssue(report, "PRESET_UNKNOWN", "skills.unknown_preset.pipeline[0].timeline.preset");
        assertIssue(report, "PRESET_PARAMETER_UNKNOWN", "skills.unknown_param.pipeline[0].timeline.bindings.nope");
        assertIssue(report, "PRESET_PARAMETER_INVALID", "skills.particle_param.pipeline[0].timeline.bindings.particle");
        assertIssue(report, "LINT_UNKNOWN_TRACK", "skills.unknown_track.pipeline[0].timeline.bindings.radius");
        assertIssue(report, "PRESET_PARAMETER_INVALID", "skills.range.pipeline[0].timeline.bindings.count");
        assertTrue(report.issues().stream().allMatch(issue -> issue.file().equals("action/skills/bad-timeline.yml")),
                text);
    }

    @Test
    void validTimelineSoundsLintCleanAndSimulateCues(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("sound-workspace"));
        writeAnimations(root, EXTRA_ANIMATIONS);
        writeSkill(root, "sound.yml", SOUND_SKILL);
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
        assertEquals(0, analysis.report().errorCount(), () -> analysis.report().formatText(false, "test"));
        assertEquals(0, analysis.report().warningCount(), () -> analysis.report().formatText(false, "test"));

        SimulationResult result = TestSupport.simulate(analysis, "timelinesound/cast", SimulationRequest.defaults());
        assertTrue(result.success(), result.message());
        List<SimulationResult.SimEvent> sounds = TestSupport.eventsOfType(result, "sound");
        assertEquals(2, sounds.size());
        assertEquals("entity.blaze.shoot", sounds.get(0).data().get("key"));
        assertEquals(0.5D, ((Number) sounds.get(0).data().get("volume")).doubleValue(), 1.0e-9D);
        assertEquals(1.2D, ((Number) sounds.get(0).data().get("pitch")).doubleValue(), 1.0e-9D);
        assertEquals("octant:pulse", sounds.get(0).data().get("timeline"));
        assertEquals("block.anvil.land", sounds.get(1).data().get("key"));
        assertEquals(1.0D, ((Number) sounds.get(1).data().get("volume")).doubleValue(), 1.0e-9D);
        assertEquals(1.0D, ((Number) sounds.get(1).data().get("pitch")).doubleValue(), 1.0e-9D);
        assertTrue(result.trace().contains(
                "timeline animation=octant:pulse preset=octant:frost-ring bindings=0 every=2 ticks=4 sounds=2"),
                result.trace().toString());
        assertTrue(result.trace().contains(
                "timeline sound key=entity.blaze.shoot tick=0 volume=0.5 pitch=1.2"),
                result.trace().toString());
        assertTrue(result.trace().contains(
                "timeline sound key=block.anvil.land tick=3 volume=1.0 pitch=1.0"),
                result.trace().toString());
        assertTrue(result.timeline().stream().anyMatch(sample -> sample.tick() == 0L
                && sample.events().stream().anyMatch(e -> e.type().equals("sound")
                        && "entity.blaze.shoot".equals(e.data().get("key")))));
        assertTrue(result.timeline().stream().anyMatch(sample -> sample.tick() == 3L
                && sample.events().stream().anyMatch(e -> e.type().equals("sound")
                        && "block.anvil.land".equals(e.data().get("key")))));
        assertTrue(result.timeline().stream().anyMatch(sample -> sample.tick() == 4L
                && sample.events().stream().anyMatch(e -> e.type().equals("message"))));
    }

    @Test
    void invalidTimelineSoundsReportLintCodes(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("bad-sound-workspace"));
        writeAnimations(root, EXTRA_ANIMATIONS);
        writeSkill(root, "bad-sound.yml", """
                schema-version: 1
                module: action
                namespace: badsound

                skills:
                  sound_range:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: pulse
                          preset: frost-ring
                          sounds:
                            - at: 5
                              key: entity.blaze.shoot
                  sound_fields:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: pulse
                          preset: frost-ring
                          sounds:
                            - at: 1
                              key: " "
                              volume: 12
                              pitch: 0.2
                              bogus: 1
                  sound_types:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: pulse
                          preset: frost-ring
                          sounds: entity.blaze.shoot
                  sound_missing:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: pulse
                          preset: frost-ring
                          sounds:
                            - at: 1
                """);

        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
        LintReport report = analysis.report();
        assertIssue(report, "LINT_RANGE", "skills.sound_range.pipeline[0].timeline.sounds[0].at");
        assertIssue(report, "ACT003", "skills.sound_fields.pipeline[0].timeline.sounds[0].key");
        assertIssue(report, "ACT003", "skills.sound_fields.pipeline[0].timeline.sounds[0].volume");
        assertIssue(report, "ACT003", "skills.sound_fields.pipeline[0].timeline.sounds[0].pitch");
        assertIssue(report, "ACT003", "skills.sound_fields.pipeline[0].timeline.sounds[0].bogus");
        assertIssue(report, "ACT003", "skills.sound_types.pipeline[0].timeline.sounds");
        assertIssue(report, "ACT002", "skills.sound_missing.pipeline[0].timeline.sounds[0].key");
    }

    @Test
    void simulatorRejectsSoundBeyondDuration(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("sound-overflow-workspace"));
        writeAnimations(root, EXTRA_ANIMATIONS);
        writeSkill(root, "sound-overflow.yml", """
                schema-version: 1
                module: action
                namespace: soundoverflow
                skills:
                  cast:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: pulse
                          preset: frost-ring
                          sounds:
                            - at: 5
                              key: entity.blaze.shoot
                """);
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
        SimulationResult result = TestSupport.simulate(analysis, "soundoverflow/cast", SimulationRequest.defaults());
        assertFalse(result.success(), "越界音效提示不应执行成功");
        assertEquals("STAGE_FAILED", result.failure().name());
        assertTrue(result.message().contains("不能超过时间线时长 4 tick"), result.message());
    }

    private static void assertIssue(LintReport report, String code, String path) {
        boolean found = report.issues().stream()
                .anyMatch(issue -> issue.code().equals(code) && issue.path().equals(path));
        assertTrue(found, () -> "缺少诊断 " + code + " @ " + path + "\n" + report.formatText(false, "test"));
    }

    @Test
    void simulatorResolvesEachEmissionAndContinuesAfterDuration(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("workspace"));
        writeSkill(root, "timeline.yml", VALID_SKILL);
        writeAnimations(root, EXTRA_ANIMATIONS);
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, root.toString());
        assertEquals(0, analysis.report().errorCount(), () -> analysis.report().formatText(false, "test"));

        SimulationResult result = TestSupport.simulate(analysis, "timeline/cast", SimulationRequest.defaults());
        assertTrue(result.success(), result.message());
        List<SimulationResult.SimEvent> events = TestSupport.eventsOfType(result, "timeline");
        assertEquals(1, events.size());
        SimulationResult.SimEvent event = events.get(0);
        assertEquals("octant:pulse", event.data().get("animation"));
        assertEquals("octant:frost-ring", event.data().get("preset"));
        assertEquals(2, event.data().get("every"));
        assertEquals(1, event.data().get("bindings"));
        assertEquals(3, event.data().get("emissions"));
        assertEquals(4L, ((Number) event.data().get("ticks")).longValue());
        assertTrue(result.trace().contains("timeline animation=octant:pulse preset=octant:frost-ring bindings=1 every=2 ticks=4"),
                result.trace().toString());
        assertTrue(result.trace().contains("timeline finished animation=octant:pulse ticks=4"),
                result.trace().toString());
        List<SimulationResult.SimEvent> messages = TestSupport.eventsOfType(result, "message");
        assertEquals(1, messages.size());
        assertTrue(result.timeline().stream().anyMatch(sample -> sample.tick() == 4L
                && sample.events().stream().anyMatch(e -> e.type().equals("message"))));
    }

    @Test
    void simulatorRejectsLoopTimelineAndOutOfRangeBinding(@TempDir Path temp) throws IOException {
        Path loopRoot = TestSupport.copyClean(temp.resolve("loop-workspace"));
        writeAnimations(loopRoot, EXTRA_ANIMATIONS);
        writeSkill(loopRoot, "loop.yml", """
                schema-version: 1
                module: action
                namespace: looptest
                skills:
                  cast:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline: { animation: ember_loop, preset: frost-ring }
                """);
        OfflineWorkspace.Analysis loopAnalysis = OfflineWorkspace.analyze(loopRoot, loopRoot.toString());
        SimulationResult loopResult = TestSupport.simulate(loopAnalysis, "looptest/cast", SimulationRequest.defaults());
        assertFalse(loopResult.success(), "循环时间线不应执行成功");
        assertEquals("STAGE_FAILED", loopResult.failure().name());
        assertTrue(loopResult.message().contains("只支持非循环时间线"), loopResult.message());

        Path rangeRoot = TestSupport.copyClean(temp.resolve("range-workspace"));
        writeAnimations(rangeRoot, EXTRA_ANIMATIONS);
        writeSkill(rangeRoot, "range.yml", """
                schema-version: 1
                module: action
                namespace: rangetest
                skills:
                  cast:
                    trigger: { type: right-click, item: minecraft:stick }
                    target: { type: self }
                    pipeline:
                      - timeline:
                          animation: overflow
                          preset: frost-ring
                          bindings: { count: countdown }
                """);
        OfflineWorkspace.Analysis rangeAnalysis = OfflineWorkspace.analyze(rangeRoot, rangeRoot.toString());
        SimulationResult rangeResult = TestSupport.simulate(rangeAnalysis, "rangetest/cast", SimulationRequest.defaults());
        assertFalse(rangeResult.success(), "超界绑定不应执行成功");
        assertEquals("STAGE_FAILED", rangeResult.failure().name());
        assertTrue(rangeResult.message().contains("必须在 1") || rangeResult.message().contains("超出"),
                rangeResult.message());
    }
}
