package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.cli.simulate.SimulationEngine;
import cc.wecraft.octant.cli.simulate.SimulationRequest;
import cc.wecraft.octant.cli.simulate.SimulationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulationEngineTest {

    private static final double EPS = 1.0e-9D;

    @Test
    void emberRayAppliesEnergyCooldownPresetOverrideAndDamage() {
        OfflineWorkspace.Analysis analysis = TestSupport.analyzeClean();
        SimulationResult result = TestSupport.simulate(analysis, "clean/ember", SimulationRequest.defaults());

        assertTrue(result.success());
        assertEquals(ActionFailure.NONE, result.failure());
        assertEquals("", result.message());
        assertEquals(1, result.hits());
        assertEquals(15, result.energyCost());
        assertEquals(85.0D, result.energyRemaining(), EPS);
        assertEquals(100.0D, result.energyInitial(), EPS);
        assertEquals(40L, result.cooldownTicks());
        assertTrue(result.cooldownSet());
        assertEquals(4.0D, result.damageDealt(), EPS);
        assertEquals(0.0D, result.healDone(), EPS);
        assertEquals(20.0D, result.casterHealth(), EPS);
        assertFalse(result.truncated());

        assertEquals(1, result.targets().size());
        SimulationResult.TargetState target = result.targets().get(0);
        assertEquals("target-1", target.id());
        assertEquals(16.0D, target.health(), EPS);
        assertEquals(20.0D, target.maxHealth(), EPS);
        assertTrue(target.alive());

        assertEquals(1, result.timeline().size());
        SimulationResult.TimelineSample tick0 = result.timeline().get(0);
        assertEquals(0L, tick0.tick());
        assertEquals(85.0D, tick0.energy(), EPS);
        assertEquals(20.0D, tick0.casterHealth(), EPS);
        assertEquals(1, tick0.targets().size());
        assertEquals(16.0D, tick0.targets().get(0).health(), EPS);
        assertTrue(tick0.variables().isEmpty());

        List<String> eventTypes = tick0.events().stream().map(SimulationResult.SimEvent::type).toList();
        assertEquals(List.of("particle", "damage", "message"), eventTypes);

        SimulationResult.SimEvent particle = tick0.events().get(0);
        assertEquals("octant:frost-ring", particle.data().get("preset"));
        assertEquals("ring", particle.data().get("shape"));
        assertEquals("snowflake", particle.data().get("particle"));
        assertEquals(24, particle.data().get("count"));
        assertEquals(1, particle.data().get("centers"));

        SimulationResult.SimEvent damage = tick0.events().get(1);
        assertEquals("target-1", damage.data().get("target"));
        assertEquals(4.0D, damage.data().get("applied"));
        assertEquals(16.0D, damage.data().get("healthAfter"));

        assertEquals("余烬命中 ZOMBIE", tick0.events().get(2).data().get("text"));

        assertTrue(result.trace().contains("targets=1 trigger=api"));
        assertTrue(result.trace().contains("particle preset=octant:frost-ring shape=ring count=24"));
        assertTrue(result.trace().contains("stage#3 message"));
        assertTrue(result.animations().isEmpty());
    }

    @Test
    void immediateFailuresNeverChargeEnergyOrSetCooldown() {
        OfflineWorkspace.Analysis clean = TestSupport.analyzeClean();

        SimulationResult permission = TestSupport.simulate(
                clean, "clean/ember", SimulationRequest.defaults().withPermission(false));
        assertImmediateFailure(permission, ActionFailure.PERMISSION, 100.0D);
        assertTrue(permission.message().contains("octant.skill.ember"), permission.message());

        SimulationResult cooldown = TestSupport.simulate(
                clean, "clean/ember", SimulationRequest.defaults().withCooldownRemaining(5L));
        assertImmediateFailure(cooldown, ActionFailure.COOLDOWN, 100.0D);
        assertEquals(40L, cooldown.cooldownTicks());
        assertTrue(cooldown.message().contains("5"), cooldown.message());

        SimulationResult energy = TestSupport.simulate(
                clean, "clean/ember", SimulationRequest.defaults().withEnergy(10.0D));
        assertImmediateFailure(energy, ActionFailure.ENERGY, 10.0D);

        SimulationResult noTargetForStorm = TestSupport.simulate(
                clean, "clean/storm", SimulationRequest.defaults().withTargets(0));
        assertImmediateFailure(noTargetForStorm, ActionFailure.TARGET_MISSING, 100.0D);
    }

    @Test
    void leadingRequireBlocksBeforeCooldownAndEnergy() {
        OfflineWorkspace.Analysis clean = TestSupport.analyzeClean();
        SimulationRequest lowEnergy = new SimulationRequest(
                2, 10.0D, 20.0D, 20.0D, 20.0D, 20.0D, 0L, 1200L,
                Map.of(), "api", "world", true, 30L, "zombie", List.of(), 0);
        SimulationResult result = TestSupport.simulate(clean, "clean/storm", lowEnergy);

        assertImmediateFailure(result, ActionFailure.REQUIREMENT_NOT_MET, 10.0D);
        assertEquals("能量或目标不足", result.message());
        assertTrue(result.trace().contains("require blocked: energy >= 20 && target_exists"), result.trace().toString());
        assertTrue(result.timeline().get(0).events().get(0).data().containsKey("failure"));
    }

    @Test
    void stormRunsConditionalDelayRepeatAndProbabilityTimeline() {
        OfflineWorkspace.Analysis clean = TestSupport.analyzeClean();
        SimulationResult result = TestSupport.simulate(
                clean, "clean/storm", SimulationRequest.defaults().withTargets(2));

        assertTrue(result.success());
        assertEquals(ActionFailure.NONE, result.failure());
        assertEquals(2, result.hits());
        assertEquals(30, result.energyCost());
        assertEquals(70.0D, result.energyRemaining(), EPS);
        assertEquals(60L, result.cooldownTicks());
        assertTrue(result.cooldownSet());
        assertEquals(12.0D, result.damageDealt(), EPS);
        assertEquals(0.0D, result.healDone(), EPS);
        assertFalse(result.truncated());
        assertEquals(2, result.targets().size());
        assertEquals(14.0D, result.targets().get(0).health(), EPS);
        assertEquals(14.0D, result.targets().get(1).health(), EPS);
        assertEquals("target-1", result.targets().get(0).id());
        assertEquals("target-2", result.targets().get(1).id());

        List<Long> ticks = result.timeline().stream().map(SimulationResult.TimelineSample::tick).toList();
        assertEquals(List.of(0L, 10L, 15L), ticks);

        SimulationResult.TimelineSample tick0 = result.timeline().get(0);
        assertEquals(70.0D, tick0.energy(), EPS);
        assertEquals(31.0D, tick0.variables().get("combo"));
        List<String> tick0Types = tick0.events().stream().map(SimulationResult.SimEvent::type).toList();
        assertEquals(List.of("require", "set-var", "condition", "particle", "damage", "damage", "delay"), tick0Types);
        assertEquals(Boolean.TRUE, tick0.events().get(0).data().get("ok"));
        assertEquals("combo", tick0.events().get(1).data().get("name"));
        assertEquals(31.0D, tick0.events().get(1).data().get("value"));
        assertEquals(Boolean.TRUE, tick0.events().get(2).data().get("result"));
        SimulationResult.SimEvent preset = tick0.events().get(3);
        assertEquals("octant:ember-helix", preset.data().get("preset"));
        assertEquals("helix", preset.data().get("shape"));
        assertEquals(28, preset.data().get("count"));
        assertEquals(2, preset.data().get("centers"));
        assertEquals(10L, tick0.events().get(6).data().get("ticks"));

        SimulationResult.TimelineSample tick10 = result.timeline().get(1);
        assertEquals(31.0D, tick10.variables().get("combo"));
        assertEquals(List.of("repeat", "give-item", "sound"),
                tick10.events().stream().map(SimulationResult.SimEvent::type).toList());
        assertEquals(Map.of("times", 2, "interval", 5L), tick10.events().get(0).data());
        assertEquals("emerald", tick10.events().get(1).data().get("material"));
        assertEquals(Boolean.FALSE, tick10.events().get(1).data().get("checked"));
        assertEquals("entity.blaze.shoot", tick10.events().get(2).data().get("key"));

        SimulationResult.TimelineSample tick15 = result.timeline().get(2);
        assertEquals(List.of("give-item", "sound", "probability"),
                tick15.events().stream().map(SimulationResult.SimEvent::type).toList());
        SimulationResult.SimEvent probability = tick15.events().get(2);
        assertEquals(0.5D, probability.data().get("chance"));
        assertEquals(new Random(0L).nextDouble(), probability.data().get("roll"));
        assertEquals(Boolean.FALSE, probability.data().get("hit"));
        assertTrue(TestSupport.eventsOfType(result, "actionbar").isEmpty());

        // 同一 seed 可复现；换到首个命中 seed 后走 then 分支并渲染运行时变量。
        long hitSeed = 0L;
        while (new Random(hitSeed).nextDouble() >= 0.5D) {
            hitSeed++;
        }
        SimulationRequest seeded = new SimulationRequest(
                2, 100.0D, 20.0D, 20.0D, 20.0D, 20.0D, hitSeed, 1200L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0);
        SimulationResult hit = TestSupport.simulate(clean, "clean/storm", seeded);
        SimulationResult repeat = TestSupport.simulate(clean, "clean/storm", seeded);
        List<SimulationResult.SimEvent> actionbars = TestSupport.eventsOfType(hit, "actionbar");
        assertEquals(1, actionbars.size());
        assertEquals("连击 31", actionbars.get(0).data().get("text"));
        SimulationResult.SimEvent hitProbability = TestSupport.eventsOfType(hit, "probability").get(0);
        assertEquals(Boolean.TRUE, hitProbability.data().get("hit"));
        assertEquals(hitProbability.data().get("roll"),
                TestSupport.eventsOfType(repeat, "probability").get(0).data().get("roll"));
        assertEquals(new Random(hitSeed).nextDouble(),
                TestSupport.eventsOfType(repeat, "probability").get(0).data().get("roll"));

        List<String> traces = result.trace();
        assertTrue(traces.contains("require ok: energy >= 20 && target_exists"), traces.toString());
        assertTrue(traces.contains("set-var combo=31"), traces.toString());
        assertTrue(traces.contains("condition true: combo >= 2"), traces.toString());
        assertTrue(traces.contains("particle preset=octant:ember-helix shape=helix count=28"), traces.toString());
        assertTrue(traces.contains("probability skipped chance=0.5"), traces.toString());
        assertTrue(traces.contains("stage#8 give-item"), traces.toString());
        assertTrue(traces.contains("stage#10 give-item"), traces.toString());
        assertTrue(traces.contains("stage#11 sound"), traces.toString());
        assertTrue(traces.contains("stage#12 probability"), traces.toString());
        assertEquals(2, traces.stream().filter(line -> line.endsWith(" give-item")).count());
    }

    @Test
    void aegisHealsCasterAndRendersTitleSubtitle() {
        OfflineWorkspace.Analysis clean = TestSupport.analyzeClean();
        SimulationRequest request = new SimulationRequest(
                1, 20.0D, 10.0D, 20.0D, 20.0D, 20.0D, 0L, 1200L,
                Map.of(), "sneak", "world", true, 0L, "zombie", List.of(), 0);
        SimulationResult result = TestSupport.simulate(clean, "clean/aegis", request);

        assertTrue(result.success());
        assertEquals(1, result.hits());
        assertEquals(10, result.energyCost());
        assertEquals(10.0D, result.energyRemaining(), EPS);
        assertEquals(20L, result.cooldownTicks());
        assertTrue(result.cooldownSet());
        assertEquals(0.0D, result.damageDealt(), EPS);
        assertEquals(4.0D, result.healDone(), EPS);
        assertEquals(14.0D, result.casterHealth(), EPS);
        assertEquals(1, result.targets().size());
        assertEquals("caster", result.targets().get(0).id());
        assertEquals(14.0D, result.targets().get(0).health(), EPS);

        SimulationResult.TimelineSample tick0 = result.timeline().get(0);
        List<String> types = tick0.events().stream().map(SimulationResult.SimEvent::type).toList();
        assertEquals(List.of("heal", "title", "particle"), types);
        SimulationResult.SimEvent heal = tick0.events().get(0);
        assertEquals("caster", heal.data().get("target"));
        assertEquals(4.0D, heal.data().get("applied"));
        assertEquals(14.0D, heal.data().get("healthAfter"));
        SimulationResult.SimEvent title = tick0.events().get(1);
        assertEquals("护盾", title.data().get("title"));
        assertEquals("caster", title.data().get("subtitle"));
        assertEquals(5, title.data().get("fadeIn"));
        assertEquals(20, title.data().get("stay"));
        assertEquals(5, title.data().get("fadeOut"));
        SimulationResult.SimEvent particle = tick0.events().get(2);
        assertEquals("end_rod", particle.data().get("particle"));
        assertEquals(10, particle.data().get("count"));
        assertEquals("raw", particle.data().get("shape"));
        assertTrue(result.trace().contains("targets=1 trigger=sneak"), result.trace().toString());
    }

    @Test
    void midPipelineRequireAbortsKeepingCostHitsAndPriorDamage(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  cooldown: 2s
                  energy: 20
                target:
                  type: nearby
                  range: 5
                  max-targets: 2
                  allow-empty: false
                pipeline:
                  - damage:
                      amount: 3
                  - require:
                      condition: "health < 5"
                      message: "血量太低"
                  - damage:
                      amount: 99
                """;
        SimulationResult result = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults().withTargets(2));

        assertFalse(result.success());
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, result.failure());
        assertEquals("血量太低", result.message());
        assertEquals(2, result.hits());
        assertEquals(20, result.energyCost());
        assertEquals(80.0D, result.energyRemaining(), EPS);
        assertTrue(result.cooldownSet());
        assertEquals(40L, result.cooldownTicks());
        assertEquals(6.0D, result.damageDealt(), EPS);
        assertEquals(17.0D, result.targets().get(0).health(), EPS);
        assertEquals(17.0D, result.targets().get(1).health(), EPS);

        SimulationResult.TimelineSample tick0 = result.timeline().get(0);
        List<String> types = tick0.events().stream().map(SimulationResult.SimEvent::type).toList();
        assertEquals(List.of("damage", "damage", "require", "fail"), types);
        assertEquals(Boolean.FALSE, tick0.events().get(2).data().get("ok"));
        assertEquals("REQUIREMENT_NOT_MET", tick0.events().get(3).data().get("failure"));
        assertTrue(result.trace().contains("aborted REQUIREMENT_NOT_MET 血量太低"), result.trace().toString());
        assertEquals(2, TestSupport.eventsOfType(result, "damage").size());
    }

    @Test
    void targetMissingWithoutLeadingRequireDoesNotChargeOrSetCooldown(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  cooldown: 1s
                  energy: 20
                target:
                  type: nearby
                  range: 5
                  max-targets: 2
                  allow-empty: false
                pipeline:
                  - damage:
                      amount: 1
                """;
        SimulationResult result = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults().withTargets(0));
        assertImmediateFailure(result, ActionFailure.TARGET_MISSING, 100.0D);
        assertEquals(20L, result.cooldownTicks());
        assertEquals(0.0D, result.damageDealt(), EPS);
    }

    @Test
    void areaAndRayRetargetLivingPoolAndDamageClampsAtZero(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 10
                  cooldown: 1s
                target:
                  type: nearby
                  range: 5
                  max-targets: 2
                  allow-empty: true
                pipeline:
                  - damage:
                      amount: 20
                  - area:
                      radius: 6
                      max-targets: 3
                      allow-empty: true
                  - damage:
                      amount: 5
                  - ray:
                      range: 10
                      max-targets: 2
                      allow-empty: true
                  - damage:
                      amount: 25
                """;
        SimulationResult result = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults().withTargets(3));

        assertTrue(result.success());
        assertEquals(1, result.hits());
        assertEquals(10, result.energyCost());
        assertEquals(90.0D, result.energyRemaining(), EPS);
        assertEquals(60.0D, result.damageDealt(), EPS);
        assertEquals(1, result.targets().size());
        assertEquals("target-3", result.targets().get(0).id());
        assertEquals(0.0D, result.targets().get(0).health(), EPS);
        assertFalse(result.targets().get(0).alive());

        List<SimulationResult.SimEvent> damage = TestSupport.eventsOfType(result, "damage");
        assertEquals(4, damage.size());
        assertEquals("target-1", damage.get(0).data().get("target"));
        assertEquals(20.0D, damage.get(0).data().get("applied"));
        assertEquals(0.0D, damage.get(0).data().get("healthAfter"));
        SimulationResult.SimEvent lastDamage = damage.get(3);
        assertEquals("target-3", lastDamage.data().get("target"));
        assertEquals(25.0D, lastDamage.data().get("amount"));
        assertEquals(15.0D, lastDamage.data().get("applied"));
        assertEquals(0.0D, lastDamage.data().get("healthAfter"));

        List<SimulationResult.SimEvent> targetsEvents = TestSupport.eventsOfType(result, "targets");
        assertEquals(2, targetsEvents.size());
        assertEquals("area", targetsEvents.get(0).data().get("source"));
        assertEquals(1, targetsEvents.get(0).data().get("count"));
        assertEquals(List.of("target-3"), targetsEvents.get(0).data().get("ids"));
        assertEquals("ray", targetsEvents.get(1).data().get("source"));
        assertEquals(1, targetsEvents.get(1).data().get("count"));
        assertTrue(result.trace().contains("targets now=1"), result.trace().toString());
    }

    @Test
    void deadTargetsAreSkippedByDamageAndHeal(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 0
                target:
                  type: nearby
                  range: 5
                  max-targets: 2
                  allow-empty: false
                pipeline:
                  - damage:
                      amount: 20
                  - damage:
                      amount: 5
                  - heal:
                      amount: 5
                """;
        SimulationResult result = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults().withTargets(2));
        assertTrue(result.success());
        assertEquals(2, result.hits());
        assertEquals(40.0D, result.damageDealt(), EPS);
        assertEquals(0.0D, result.healDone(), EPS);
        assertEquals(0, result.energyCost());
        assertFalse(result.cooldownSet());
        assertFalse(result.targets().get(0).alive());
        assertFalse(result.targets().get(1).alive());
        List<SimulationResult.SimEvent> damages = TestSupport.eventsOfType(result, "damage");
        assertEquals(3, damages.size());
        assertEquals(0, damages.get(2).data().get("targets"));
        List<SimulationResult.SimEvent> heals = TestSupport.eventsOfType(result, "heal");
        assertEquals(1, heals.size());
        assertEquals(0, heals.get(0).data().get("targets"));
    }

    @Test
    void continueOnErrorRecordsIgnoredFailureAndKeepsRunning(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 5
                target:
                  type: self
                pipeline:
                  - particle:
                      preset: no-such-preset
                    continue-on-error: true
                  - damage:
                      amount: 2
                  - message:
                      text: "still here {target}"
                """;
        SimulationResult result = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults());
        assertTrue(result.success());
        assertEquals(ActionFailure.NONE, result.failure());
        assertEquals(2.0D, result.damageDealt(), EPS);
        assertEquals(18.0D, result.casterHealth(), EPS);
        List<SimulationResult.SimEvent> failed = TestSupport.eventsOfType(result, "stage-failed");
        assertEquals(1, failed.size());
        assertEquals("particle", failed.get(0).data().get("type"));
        assertEquals(Boolean.TRUE, failed.get(0).data().get("ignored"));
        assertTrue(result.trace().stream().anyMatch(line -> line.contains("stage#1 particle failed (ignored)")), result.trace().toString());
        assertEquals("still here caster", TestSupport.eventsOfType(result, "message").get(0).data().get("text"));
    }

    @Test
    void stageFailureWithoutContinueOnErrorAbortsAfterCost(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 5
                  cooldown: 1s
                target:
                  type: self
                pipeline:
                  - particle:
                      preset: no-such-preset
                  - message:
                      text: "never"
                """;
        SimulationResult result = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults());
        assertFalse(result.success());
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertEquals(5, result.energyCost());
        assertEquals(95.0D, result.energyRemaining(), EPS);
        assertTrue(result.cooldownSet());
        assertEquals(1, result.hits());
        assertTrue(TestSupport.eventsOfType(result, "message").isEmpty());
        assertTrue(result.message().contains("阶段 particle 失败"), result.message());
        assertTrue(result.trace().stream().anyMatch(line -> line.startsWith("failed STAGE_FAILED")), result.trace().toString());
    }

    @Test
    void maxTicksTruncatesPendingDelayAndReportsStructuredFailure(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 5
                  cooldown: 1s
                target:
                  type: self
                pipeline:
                  - delay:
                      duration: 50t
                  - damage:
                      amount: 4
                """;
        SimulationResult truncated = TestSupport.runScenario(temp, yaml, SimulationRequest.forTests(1, 100.0D, 0L, 20L));
        assertFalse(truncated.success());
        assertEquals(ActionFailure.STAGE_FAILED, truncated.failure());
        assertTrue(truncated.truncated());
        assertEquals(5, truncated.energyCost());
        assertEquals(95.0D, truncated.energyRemaining(), EPS);
        assertTrue(truncated.cooldownSet());
        assertEquals(0.0D, truncated.damageDealt(), EPS);
        assertEquals(1, truncated.hits());
        assertTrue(truncated.message().contains("max-ticks=20"), truncated.message());
        assertEquals(List.of(0L), truncated.timeline().stream().map(SimulationResult.TimelineSample::tick).toList());
        SimulationResult.SimEvent truncate = TestSupport.eventsOfType(truncated, "truncate").get(0);
        assertEquals(50L, truncate.data().get("nextTick"));
        assertEquals(20L, truncate.data().get("maxTicks"));
        assertTrue(truncated.trace().contains("truncated nextTick=50 maxTicks=20"), truncated.trace().toString());
        assertEquals(20.0D, truncated.targets().get(0).health(), EPS);

        SimulationResult exactlyAtLimit = TestSupport.runScenario(temp, yaml, SimulationRequest.forTests(1, 100.0D, 0L, 50L));
        assertTrue(exactlyAtLimit.success());
        assertFalse(exactlyAtLimit.truncated());
        assertEquals(List.of(0L, 50L), exactlyAtLimit.timeline().stream().map(SimulationResult.TimelineSample::tick).toList());
        assertEquals(4.0D, exactlyAtLimit.damageDealt(), EPS);
        assertEquals(16.0D, exactlyAtLimit.casterHealth(), EPS);
    }

    @Test
    void markerAndPartyTargetModesFollowDummyPool(@TempDir java.nio.file.Path temp) {
        String marker = """
                cost:
                  energy: 0
                target:
                  type: marker
                  allow-empty: true
                pipeline:
                  - damage:
                      amount: 4
                  - message:
                      text: "hit {target}!"
                """;
        SimulationResult empty = TestSupport.runScenario(temp, marker, SimulationRequest.defaults());
        assertTrue(empty.success());
        assertEquals(0, empty.hits());
        assertEquals(0.0D, empty.damageDealt(), EPS);
        assertTrue(empty.targets().isEmpty());
        assertEquals("hit !", TestSupport.eventsOfType(empty, "message").get(0).data().get("text"));
        assertEquals(0, TestSupport.eventsOfType(empty, "damage").get(0).data().get("targets"));

        String party = """
                cost:
                  energy: 0
                target:
                  type: party
                  max-targets: 3
                pipeline:
                  - damage:
                      amount: 2
                """;
        SimulationResult result = TestSupport.runScenario(temp, party, SimulationRequest.defaults().withTargets(3));
        assertTrue(result.success());
        assertEquals(3, result.hits());
        assertEquals(6.0D, result.damageDealt(), EPS);
        assertEquals(18.0D, result.casterHealth(), EPS);
        assertEquals(3, result.targets().size());
        assertEquals("caster", result.targets().get(0).id());
        assertEquals("target-1", result.targets().get(1).id());
        assertEquals("target-2", result.targets().get(2).id());
        assertEquals(18.0D, result.targets().get(0).health(), EPS);
    }

    @Test
    void energyExpressionSeesPostCostPoolValue(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 30
                target:
                  type: self
                pipeline:
                  - condition:
                      condition: "energy == 70"
                      then:
                        - message:
                            text: "enough"
                      else:
                        - message:
                            text: "not enough"
                """;
        SimulationResult enough = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults().withEnergy(100.0D));
        assertTrue(enough.success());
        assertEquals("enough", TestSupport.eventsOfType(enough, "message").get(0).data().get("text"));
        assertEquals(70.0D, enough.timeline().get(0).energy(), EPS);

        SimulationResult exact = TestSupport.runScenario(temp, yaml, SimulationRequest.defaults().withEnergy(30.0D));
        assertTrue(exact.success());
        assertEquals("not enough", TestSupport.eventsOfType(exact, "message").get(0).data().get("text"));
        assertEquals(0.0D, exact.energyRemaining(), EPS);
        assertEquals(30, exact.energyCost());
    }

    @Test
    void contextVariablesAndRuntimeOverridesDriveExpressions(@TempDir java.nio.file.Path temp) {
        String yaml = """
                cost:
                  energy: 5
                target:
                  type: self
                pipeline:
                  - require:
                      condition: "combo >= 2"
                      message: "连击不足"
                  - set-var:
                      name: combo
                      value: "combo + 1"
                  - message:
                      text: "combo={combo}"
                """;
        SimulationResult blocked = TestSupport.runScenario(
                temp, yaml, SimulationRequest.defaults().withVariables(Map.of("combo", 1)));
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, blocked.failure());
        assertEquals("连击不足", blocked.message());
        assertEquals(0, blocked.energyCost());
        assertFalse(blocked.cooldownSet());
        assertEquals(100.0D, blocked.energyRemaining(), EPS);
        assertEquals(0, blocked.hits());
        assertTrue(blocked.trace().contains("require blocked: combo >= 2"), blocked.trace().toString());

        SimulationResult passed = TestSupport.runScenario(
                temp, yaml, SimulationRequest.defaults().withVariables(Map.of("combo", 2)));
        assertTrue(passed.success());
        assertEquals(5, passed.energyCost());
        assertEquals(1, passed.hits());
        assertEquals(3.0D, passed.timeline().get(0).variables().get("combo"));
        assertEquals("combo=3", TestSupport.eventsOfType(passed, "message").get(0).data().get("text"));
        assertTrue(passed.trace().contains("set-var combo=3"), passed.trace().toString());
    }

    @Test
    void animationSamplingIsDeterministicAndValidatesIds() {
        OfflineWorkspace.Analysis clean = TestSupport.analyzeClean();
        SimulationRequest request = SimulationRequest.defaults()
                .withAnimations(List.of("ember_cast", "octant:ember_loop"), 6);
        SimulationResult result = TestSupport.simulate(clean, "clean/ember", request);

        assertEquals(2, result.animations().size());
        SimulationResult.AnimationSamples cast = result.animations().get("octant:ember_cast");
        assertNotNull(cast);
        assertEquals(24L, cast.durationTicks());
        assertFalse(cast.loop());
        assertEquals(10, cast.priority());
        assertEquals(6L, cast.step());
        assertEquals(List.of(0L, 6L, 12L, 18L, 24L),
                cast.frames().stream().map(SimulationResult.AnimationFrame::tick).toList());
        assertEquals(0.5D, cast.frames().get(0).values().get("radius"), EPS);
        assertEquals(1.8D, cast.frames().get(2).values().get("radius"), EPS);
        assertEquals(1.0D, cast.frames().get(4).values().get("glow"), EPS);

        SimulationResult.AnimationSamples loop = result.animations().get("octant:ember_loop");
        assertEquals(10L, loop.durationTicks());
        assertTrue(loop.loop());
        assertEquals(6L, loop.step());
        assertEquals(List.of(0L, 6L, 10L),
                loop.frames().stream().map(SimulationResult.AnimationFrame::tick).toList());
        assertEquals(2.0D, loop.frames().get(2).values().get("scale"), EPS);

        SimulationRequest autoStep = SimulationRequest.defaults().withAnimations(List.of("ember_loop"), 0);
        SimulationResult auto = TestSupport.simulate(clean, "clean/ember", autoStep);
        SimulationResult.AnimationSamples autoSamples = auto.animations().get("octant:ember_loop");
        assertEquals(1L, autoSamples.step());
        assertEquals(11, autoSamples.frames().size());
        assertEquals(List.of(0L, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L),
                autoSamples.frames().stream().map(SimulationResult.AnimationFrame::tick).toList());

        ActionLine line = clean.compiledSkills().get("clean/ember");
        SimulationRequest unknown = SimulationRequest.defaults().withAnimations(List.of("no_such_anim"), 0);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> SimulationEngine.run(
                line, unknown, clean.configs().scriptSettings(), TestSupport.presetsOf(clean), clean.animations()));
        assertTrue(error.getMessage().contains("未知时间线"), error.getMessage());
        assertTrue(error.getMessage().contains("octant:ember_cast"), error.getMessage());
    }

    @Test
    void simulationResultSerializesStableJsonAndText() {
        OfflineWorkspace.Analysis clean = TestSupport.analyzeClean();
        SimulationResult result = TestSupport.simulate(clean, "clean/ember",
                SimulationRequest.defaults().withAnimations(List.of("ember_cast"), 1));
        String json = result.toJson("1.3.0");
        assertTrue(json.contains("\"tool\": \"octant-lint\""), json);
        assertTrue(json.contains("\"command\": \"simulate\""), json);
        assertTrue(json.contains("\"skill\": \"clean/ember\""), json);
        assertTrue(json.contains("\"success\": true"), json);
        assertTrue(json.contains("\"failure\": \"NONE\""), json);
        assertTrue(json.contains("\"hits\": 1"), json);
        assertTrue(json.contains("\"energyCost\": 15"), json);
        assertTrue(json.contains("\"cooldownTicks\": 40"), json);
        assertTrue(json.contains("\"cooldownSet\": true"), json);
        assertTrue(json.contains("\"damageDealt\": 4"), json);
        assertTrue(json.contains("\"remaining\": 85"), json);
        assertTrue(json.contains("\"animations\": {"), json);
        assertTrue(json.contains("\"octant:ember_cast\": {"), json);
        assertTrue(json.contains("\"samples\": ["), json);
        assertTrue(json.contains("\"tick\": 24"), json);
        // 6 位小数截断后不应出现 15 位原始浮点尾巴。
        assertFalse(json.contains("0.707638888888889"), json);
        assertTrue(json.contains("0.707639"), json);

        String text = result.formatText();
        assertTrue(text.startsWith("OCTANT SIMULATE clean/ember"), text);
        assertTrue(text.contains("result: SUCCESS failure=NONE"), text);
        assertTrue(text.contains("cost: energy=15 remaining=85 cooldownTicks=40 cooldownSet=true"), text);
        assertTrue(text.contains("effect: hits=1 damage=4 heal=0 truncated=false"), text);
        assertTrue(text.contains("targets: target-1=16/20"), text);
        assertTrue(text.contains("tick 0 energy=85 caster=20/20 events=particle("), text);
        assertTrue(text.contains("animation octant:ember_cast duration=24 loop=false step=1"), text);
        assertTrue(text.contains("tick 12 {radius=1.8, glow=0.25}"), text);

        assertNull(result.toMap("1.3.0").get("missing"));
    }

    private static void assertImmediateFailure(SimulationResult result, ActionFailure failure, double remaining) {
        assertFalse(result.success());
        assertEquals(failure, result.failure());
        assertFalse(result.message().isBlank());
        assertEquals(0, result.hits());
        assertEquals(0, result.energyCost());
        assertFalse(result.cooldownSet());
        assertEquals(0.0D, result.damageDealt(), EPS);
        assertEquals(0.0D, result.healDone(), EPS);
        assertEquals(remaining, result.energyRemaining(), EPS);
        assertFalse(result.truncated());
        assertTrue(result.targets().isEmpty());
        assertEquals(1, result.timeline().size());
        SimulationResult.TimelineSample tick0 = result.timeline().get(0);
        assertEquals(0L, tick0.tick());
        assertEquals(remaining, tick0.energy(), EPS);
        assertEquals(1, tick0.events().size());
        SimulationResult.SimEvent event = tick0.events().get(0);
        assertEquals("fail", event.type());
        assertEquals(failure.name(), event.data().get("failure"));
    }
}
