package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;
import cc.wecraft.octant.internal.text.PlainTextService;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * require 阶段端到端离线单测：阶段目录 / 编译期诊断 ACT014、ACT015 /
 * 运行期阻断中止 {@code REQUIREMENT_NOT_MET} / 求值错误遵守 continue-on-error /
 * 前置 require 预检辅助。
 */
class ActionRequireTest {

    private static final StageCatalog CATALOG = new StageCatalog();
    private static final TextService TEXT = new PlainTextService();
    private static final TargetResolver TARGET_RESOLVER = new TargetResolver();

    private static SimpleExpressionEngine engine() {
        return new SimpleExpressionEngine(
                ExpressionLimits.defaults(), Set.copyOf(ScriptSettings.DEFAULT_WHITELIST));
    }

    private static ActionCompilerSupport compilerWithScript() {
        return new ActionCompilerSupport(CATALOG, ActionLimits.defaults(),
                new ScriptRequireGate(ActionRequireTest::engine));
    }

    private static ActionCompilerSupport compilerWithoutScript() {
        return new ActionCompilerSupport(CATALOG, ActionLimits.defaults());
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static ActionLine compile(ActionCompilerSupport compiler, Object... stages) {
        Map<String, Object> document = map("pipeline", List.of(stages));
        return compiler.compile(new ActionDefinition("demo/require-test", "", "test.yml", document));
    }

    private static List<ActionDiagnostic> diagnose(ActionCompilerSupport compiler, Object... stages) {
        Map<String, Object> document = map("pipeline", List.of(stages));
        return compiler.diagnose(new ActionDefinition("demo/require-test", "", "test.yml", document));
    }

    private static List<String> codes(List<ActionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ActionDiagnostic::code).toList();
    }

    private static Map<String, Object> requireStage(String condition) {
        return map("require", map("condition", condition));
    }

    private static Map<String, Object> requireStage(String condition, String message) {
        return map("require", map("condition", condition, "message", message));
    }

    private static Map<String, Object> messageStage(String text) {
        return map("message", map("text", text));
    }

    private static LivingEntity zombie() {
        return ActionTestDoubles.living(UUID.randomUUID(), EntityType.ZOMBIE, 5.0D, 20.0D, Set.of("boss"));
    }

    private static ActionContext context(UUID casterId, Map<String, Object> variables) {
        return new ActionContext(casterId, null, "world_nether", "right-click", Map.of(), variables);
    }

    private static ActionResult run(
            ActionLine line,
            ActionTestDoubles.RecordingPlayer caster,
            List<LivingEntity> targets,
            RequireGate gate,
            ActionContext context) {
        ActionExecution execution = new ActionExecution(
                ActionTestDoubles.noopScheduler(), TEXT, TARGET_RESOLVER, Map.of(),
                line, context, caster.player, targets, 0, gate, null);
        execution.start();
        return execution.result();
    }

    // ── 阶段目录 ──────────────────────────────────────────────────────────────

    @Test
    void stageCatalogRegistersRequireAsTwentyFirstBuiltin() {
        assertEquals(24, CATALOG.descriptors().size());
        assertTrue(CATALOG.supports("require"));
        assertFalse(CATALOG.custom("require"));
        var descriptor = CATALOG.find("require");
        assertNotNull(descriptor);
        assertTrue(descriptor.requiredParameters().contains("condition"));
    }

    // ── 编译期诊断 ────────────────────────────────────────────────────────────

    @Test
    void compilesRequireStageWithConditionAndMessage() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health_percent < 0.3 && target_exists", "生命须低于30%"),
                messageStage("second"));
        assertEquals(2, line.stages().size());
        assertEquals(2, line.stageCount());
        ActionStage require = line.stages().get(0);
        assertEquals("require", require.type());
        assertEquals("health_percent < 0.3 && target_exists", require.string("condition", ""));
        assertEquals("生命须低于30%", require.string("message", ""));
        assertEquals("message", line.stages().get(1).type());
    }

    @Test
    void booleanLiteralConditionCompiles() {
        ActionLine line = compile(compilerWithScript(), requireStage("true"));
        assertEquals("true", line.stages().get(0).string("condition", ""));
        ActionLine literal = compile(compilerWithScript(), map("require", map("condition", true)));
        assertEquals(Boolean.TRUE, literal.stages().get(0).parameters().get("condition"));
    }

    @Test
    void missingConditionReportsAct002() {
        List<ActionDiagnostic> diagnostics = diagnose(compilerWithScript(), map("require", map("message", "x")));
        assertEquals(List.of("ACT002"), codes(diagnostics));
        assertEquals("pipeline[0].require.condition", diagnostics.get(0).path());
    }

    @Test
    void blankConditionReportsAct002Only() {
        List<ActionDiagnostic> diagnostics = diagnose(compilerWithScript(), requireStage("   "));
        assertEquals(List.of("ACT002"), codes(diagnostics));
    }

    @Test
    void nonStringNonBooleanConditionReportsAct003() {
        List<ActionDiagnostic> diagnostics = diagnose(compilerWithScript(), map("require", map("condition", 123)));
        assertEquals(List.of("ACT003"), codes(diagnostics));
        assertEquals("pipeline[0].require.condition", diagnostics.get(0).path());
        List<ActionDiagnostic> listValue = diagnose(compilerWithScript(), map("require", map("condition", List.of("a"))));
        assertEquals(List.of("ACT003"), codes(listValue));
    }

    @Test
    void scriptDisabledReportsAct014() {
        List<ActionDiagnostic> noHook = diagnose(compilerWithoutScript(), requireStage("health > 0"));
        assertEquals(List.of("ACT014"), codes(noHook));
        assertEquals("pipeline[0].require.condition", noHook.get(0).path());
        assertTrue(noHook.get(0).message().contains("script"), noHook.get(0).message());

        ActionCompilerSupport disabledEngine = new ActionCompilerSupport(
                CATALOG, ActionLimits.defaults(), new ScriptRequireGate(() -> null));
        List<ActionDiagnostic> gateOff = diagnose(disabledEngine, requireStage("health > 0"));
        assertEquals(List.of("ACT014"), codes(gateOff));
    }

    @Test
    void invalidExpressionReportsAct015() {
        List<ActionDiagnostic> unknown = diagnose(compilerWithScript(), requireStage("secret > 0"));
        assertEquals(List.of("ACT015"), codes(unknown));
        assertEquals("pipeline[0].require.condition", unknown.get(0).path());
        assertTrue(unknown.get(0).message().contains("SCRIPT_UNKNOWN_VARIABLE"), unknown.get(0).message());

        List<ActionDiagnostic> syntax = diagnose(compilerWithScript(), requireStage("1 +"));
        assertEquals(List.of("ACT015"), codes(syntax));
        assertTrue(syntax.get(0).message().contains("SCRIPT_SYNTAX"), syntax.get(0).message());

        List<ActionDiagnostic> arity = diagnose(compilerWithScript(), requireStage("min(1)"));
        assertEquals(List.of("ACT015"), codes(arity));
        assertTrue(arity.get(0).message().contains("SCRIPT_ARITY"), arity.get(0).message());
    }

    @Test
    void requireRejectsChildrenWithAct012() {
        List<ActionDiagnostic> diagnostics = diagnose(compilerWithScript(),
                map("require", map("condition", "health > 0", "pipeline", List.of(messageStage("child")))));
        assertEquals(List.of("ACT012"), codes(diagnostics));
        assertEquals("pipeline[0]", diagnostics.get(0).path());
    }

    @Test
    void diagnoseCollectsRequireAndOtherStageErrorsTogether() {
        List<ActionDiagnostic> diagnostics = diagnose(compilerWithScript(),
                requireStage("secret > 0"),
                messageStage("ok"),
                map("delay", map("duration", 0)));
        assertEquals(List.of("ACT015", "ACT003"), codes(diagnostics));
        assertEquals("pipeline[0].require.condition", diagnostics.get(0).path());
        assertEquals("pipeline[2].delay.duration", diagnostics.get(1).path());
    }

    // ── 运行期：阻断与继续 ────────────────────────────────────────────────────

    @Test
    void blockedLeadingRequireAbortsWithCustomReasonAndSkipsFollowingStages() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health_percent < 0.3", "生命须低于30%"),
                messageStage("second"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 15.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionExecution execution = new ActionExecution(
                ActionTestDoubles.noopScheduler(), TEXT, TARGET_RESOLVER, Map.of(),
                line, context(caster.id, Map.of()), caster.player, List.of(zombie()), 0,
                new ScriptRequireGate(ActionRequireTest::engine), null);

        execution.start();
        ActionResult result = execution.result();

        assertTrue(execution.isDone(), "阻断中止后执行器应处于完成态，便于 active 清理");
        assertFalse(result.success());
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, result.failure());
        assertEquals("生命须低于30%", result.message());
        assertEquals(1, result.hits());
        assertEquals(0, result.energyCost());
        assertTrue(result.trace().contains("require blocked: health_percent < 0.3"), result.trace().toString());
        assertTrue(result.trace().stream().noneMatch(item -> item.startsWith("stage#2")), result.trace().toString());
        assertTrue(caster.messages.isEmpty(), "后续 message 阶段不应执行");
    }

    @Test
    void blockedRequireWithoutMessageUsesDefaultReason() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health_percent < 0.3"),
                messageStage("second"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 15.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionResult result = run(line, caster, List.of(zombie()),
                new ScriptRequireGate(ActionRequireTest::engine), context(caster.id, Map.of()));
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, result.failure());
        assertEquals("条件不满足：health_percent < 0.3", result.message());
        assertTrue(caster.messages.isEmpty());
    }

    @Test
    void metRequireContinuesFollowingStages() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health_percent < 0.3 && target_type == 'zombie' && contains(target_tags, 'boss')"),
                messageStage("second"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 4.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionResult result = run(line, caster, List.of(zombie()),
                new ScriptRequireGate(ActionRequireTest::engine), context(caster.id, Map.of()));

        assertTrue(result.success(), result.trace().toString());
        assertEquals(ActionFailure.NONE, result.failure());
        assertEquals("", result.message());
        assertTrue(result.trace().contains("require ok: health_percent < 0.3 && target_type == 'zombie' && contains(target_tags, 'boss')"));
        assertTrue(result.trace().contains("stage#2 message"));
        assertEquals(List.of("second"), caster.messages);
    }

    @Test
    void booleanLiteralTrueConditionPasses() {
        ActionLine line = compile(compilerWithScript(), map("require", map("condition", true)), messageStage("ok"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 1.0D, 20.0D, 0, 0, false, true, "world_nether");
        ActionResult result = run(line, caster, List.of(),
                new ScriptRequireGate(ActionRequireTest::engine), context(caster.id, Map.of()));
        assertTrue(result.success(), result.trace().toString());
        assertEquals(List.of("ok"), caster.messages);
    }

    @Test
    void evaluationErrorFailsStageAndStopsPipeline() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("combo > 2", "需要连击"),
                messageStage("second"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionResult result = run(line, caster, List.of(zombie()),
                new ScriptRequireGate(ActionRequireTest::engine), context(caster.id, Map.of()));

        assertFalse(result.success());
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertTrue(result.message().startsWith("阶段 require 失败："), result.message());
        assertTrue(result.message().contains("SCRIPT_MISSING_VARIABLE"), result.message());
        assertTrue(result.trace().stream().anyMatch(item -> item.startsWith("failed STAGE_FAILED")), result.trace().toString());
        assertTrue(caster.messages.isEmpty());
    }

    @Test
    void continueOnErrorRequireSkipsToNextStage() {
        Map<String, Object> stage = map("require",
                map("condition", "health + true > 0", "message", "x", "continue-on-error", true));
        ActionLine line = compile(compilerWithScript(), stage, messageStage("continued"));
        assertTrue(line.stages().get(0).continueOnError());
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionResult result = run(line, caster, List.of(zombie()),
                new ScriptRequireGate(ActionRequireTest::engine), context(caster.id, Map.of()));

        assertTrue(result.success(), result.trace().toString());
        assertTrue(result.trace().stream().anyMatch(item -> item.contains("require failed (ignored)")), result.trace().toString());
        assertEquals(List.of("continued"), caster.messages);
    }

    @Test
    void missingGateFailsStage() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health > 0"),
                messageStage("second"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionResult result = run(line, caster, List.of(zombie()), null, context(caster.id, Map.of()));
        assertFalse(result.success());
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertTrue(result.message().contains("script 模块未启用"), result.message());
        assertTrue(caster.messages.isEmpty());
    }

    @Test
    void energyProviderFlowsIntoRequireEvaluation() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("energy >= 10", "能量不足"),
                messageStage("second"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionTestDoubles.Energy provider = new ActionTestDoubles.Energy(15.0D);
        ScriptRequireGate gate = new ScriptRequireGate(ActionRequireTest::engine);

        ActionExecution met = new ActionExecution(
                ActionTestDoubles.noopScheduler(), TEXT, TARGET_RESOLVER, Map.of(),
                line, context(caster.id, Map.of()), caster.player, List.of(), 0, gate, provider);
        met.start();
        assertTrue(met.result().success(), met.result().trace().toString());
        assertEquals(List.of("second"), caster.messages);

        ActionTestDoubles.RecordingPlayer weak = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        ActionTestDoubles.Energy low = new ActionTestDoubles.Energy(5.0D);
        ActionExecution blocked = new ActionExecution(
                ActionTestDoubles.noopScheduler(), TEXT, TARGET_RESOLVER, Map.of(),
                line, context(weak.id, Map.of()), weak.player, List.of(), 0, gate, low);
        blocked.start();
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, blocked.result().failure());
        assertEquals("能量不足", blocked.result().message());
        assertTrue(weak.messages.isEmpty());
    }

    // ── 前置 require 预检辅助 ─────────────────────────────────────────────────

    @Test
    void leadingRequiresOnlyConsidersLeadingRun() {
        ActionLine leading = compile(compilerWithScript(),
                requireStage("health > 0"),
                requireStage("level >= 1"),
                messageStage("x"));
        assertEquals(2, SimpleActionRunner.leadingRequires(leading.stages()).size());

        ActionLine later = compile(compilerWithScript(),
                messageStage("x"),
                requireStage("health > 0"));
        assertTrue(SimpleActionRunner.leadingRequires(later.stages()).isEmpty());

        ActionLine single = compile(compilerWithScript(), messageStage("x"));
        assertTrue(SimpleActionRunner.leadingRequires(single.stages()).isEmpty());
    }

    @Test
    void precheckReturnsNullWhenAllLeadingRequiresPass() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health_percent < 0.5"),
                requireStage("target_exists"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 4.0D, 20.0D, 12, 7, false, true, "world_nether");
        List<ActionStage> leading = SimpleActionRunner.leadingRequires(line.stages());
        ActionResult result = SimpleActionRunner.precheckRequires(
                new ScriptRequireGate(ActionRequireTest::engine), leading,
                context(caster.id, Map.of()), caster.player, List.of(zombie()), null);
        assertNull(result);
    }

    @Test
    void precheckReportsBlockingReasonFromFailingRequire() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health > 0"),
                requireStage("health_percent < 0.3", "生命须低于30%"),
                messageStage("x"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 15.0D, 20.0D, 12, 7, false, true, "world_nether");
        List<ActionStage> leading = SimpleActionRunner.leadingRequires(line.stages());
        ActionResult result = SimpleActionRunner.precheckRequires(
                new ScriptRequireGate(ActionRequireTest::engine), leading,
                context(caster.id, Map.of()), caster.player, List.of(zombie()), null);
        assertNotNull(result);
        assertFalse(result.success());
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, result.failure());
        assertEquals("生命须低于30%", result.message());
        assertEquals(0, result.energyCost());
        assertEquals(List.of("require blocked: health_percent < 0.3"), result.trace());
    }

    @Test
    void precheckWithoutGateReportsStageFailure() {
        ActionLine line = compile(compilerWithScript(), requireStage("health > 0"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        List<ActionStage> leading = SimpleActionRunner.leadingRequires(line.stages());
        ActionResult result = SimpleActionRunner.precheckRequires(
                null, leading, context(caster.id, Map.of()), caster.player, List.of(), null);
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertTrue(result.message().contains("script 模块未启用"), result.message());
        assertEquals(List.of("require unavailable"), result.trace());
    }

    @Test
    void precheckRuntimeErrorPointsAtStageIndex() {
        ActionLine line = compile(compilerWithScript(),
                requireStage("health > 0"),
                requireStage("health + true > 0", "x"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        List<ActionStage> leading = SimpleActionRunner.leadingRequires(line.stages());
        ActionResult result = SimpleActionRunner.precheckRequires(
                new ScriptRequireGate(ActionRequireTest::engine), leading,
                context(caster.id, Map.of()), caster.player, List.of(zombie()), null);
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertTrue(result.message().contains("SCRIPT_TYPE"), result.message());
        assertEquals(List.of("stage#2 require failed"), result.trace());
    }

    @Test
    void precheckUsesProviderEnergy() {
        ActionLine line = compile(compilerWithScript(), requireStage("energy >= 10"));
        ActionTestDoubles.RecordingPlayer caster = ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 10.0D, 20.0D, 12, 7, false, true, "world_nether");
        List<ActionStage> leading = SimpleActionRunner.leadingRequires(line.stages());
        ScriptRequireGate gate = new ScriptRequireGate(ActionRequireTest::engine);
        assertNull(SimpleActionRunner.precheckRequires(gate, leading, context(caster.id, Map.of()),
                caster.player, List.of(), new ActionTestDoubles.Energy(12.0D)));
        ActionResult blocked = SimpleActionRunner.precheckRequires(gate, leading, context(caster.id, Map.of()),
                caster.player, List.of(), new ActionTestDoubles.Energy(3.0D));
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, blocked.failure());
        assertEquals("条件不满足：energy >= 10", blocked.message());
    }

    @Test
    void expressionEngineContractIsIndependentOfBukkit() {
        ExpressionEngine engine = engine();
        assertTrue(engine.test("1 + 1 == 2", null), "null 上下文按空上下文处理");
        assertEquals(2.0D, engine.evaluate("1 + 1", null).asNumber());
        assertThrows(IllegalArgumentException.class, () -> new ExpressionLimits(0, 1, 1, 1, 1));
    }
}
