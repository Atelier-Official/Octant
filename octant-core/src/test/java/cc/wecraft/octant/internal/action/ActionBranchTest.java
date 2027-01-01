package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionResult;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.ActionTarget;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;
import cc.wecraft.octant.internal.text.PlainTextService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轮 7 动作分支与变量的离线端到端单测：condition 分支阶段、set-var 赋值阶段、
 * 局部变量作用域与写回、前置预检可见性、白名单/只读约束与编译期诊断 ACT014-ACT016。
 */
class ActionBranchTest {

    private static final StageCatalog CATALOG = new StageCatalog();
    private static final TextService TEXT = new PlainTextService();
    private static final TargetResolver TARGET_RESOLVER = new TargetResolver();

    private static SimpleExpressionEngine engine() {
        return new SimpleExpressionEngine(
                ExpressionLimits.defaults(), Set.copyOf(ScriptSettings.DEFAULT_WHITELIST));
    }

    private static SimpleExpressionEngine engineWithWhitelist(String... extra) {
        List<String> names = new ArrayList<>(ScriptSettings.DEFAULT_WHITELIST);
        for (String name : extra) {
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        return new SimpleExpressionEngine(ExpressionLimits.defaults(), Set.copyOf(names));
    }

    private static ScriptRequireGate gate() {
        return new ScriptRequireGate(ActionBranchTest::engine);
    }

    private static ScriptRequireGate gateWithWhitelist(String... extra) {
        return new ScriptRequireGate(() -> engineWithWhitelist(extra));
    }

    private static ActionCompilerSupport compilerWithScript() {
        return new ActionCompilerSupport(CATALOG, ActionLimits.defaults(), gate());
    }

    private static ActionCompilerSupport compilerWithoutScript() {
        return new ActionCompilerSupport(CATALOG, ActionLimits.defaults());
    }

    private static ActionCompilerSupport compilerWith(ScriptRequireGate gate) {
        return new ActionCompilerSupport(CATALOG, ActionLimits.defaults(), gate);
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
        return compiler.compile(new ActionDefinition("demo/branch-test", "", "test.yml", document));
    }

    private static List<ActionDiagnostic> diagnose(ActionCompilerSupport compiler, Object... stages) {
        Map<String, Object> document = map("pipeline", List.of(stages));
        return compiler.diagnose(new ActionDefinition("demo/branch-test", "", "test.yml", document));
    }

    private static List<String> codes(List<ActionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ActionDiagnostic::code).toList();
    }

    private static List<String> paths(List<ActionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ActionDiagnostic::path).toList();
    }

    private static Map<String, Object> messageStage(String text) {
        return map("message", map("text", text));
    }

    private static Map<String, Object> setVar(String name, Object value) {
        return map("set-var", map("name", name, "value", value));
    }

    private static Map<String, Object> condition(String condition, List<Object> then, List<Object> otherwise) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("condition", condition);
        if (then != null) {
            params.put("then", then);
        }
        if (otherwise != null) {
            params.put("else", otherwise);
        }
        return map("condition", params);
    }

    private static ActionContext context(UUID casterId, Map<String, Object> variables) {
        return new ActionContext(casterId, null, "world_nether", "right-click", Map.of(), variables);
    }

    private static ActionContext context(UUID casterId, Map<String, Object> variables, Map<String, String> placeholders) {
        return new ActionContext(casterId, null, "world_nether", "right-click", placeholders, variables);
    }

    private static ActionResult run(
            ActionLine line,
            ActionTestDoubles.RecordingPlayer caster,
            ActionContext context) {
        return run(line, caster, context, gate());
    }

    private static ActionResult run(
            ActionLine line,
            ActionTestDoubles.RecordingPlayer caster,
            ActionContext context,
            RequireGate gate) {
        return run(line, caster, context, List.of(caster.player), gate);
    }

    private static ActionResult run(
            ActionLine line,
            ActionTestDoubles.RecordingPlayer caster,
            ActionContext context,
            List<org.bukkit.entity.LivingEntity> targets,
            RequireGate gate) {
        ActionExecution execution = new ActionExecution(
                ActionTestDoubles.noopScheduler(), TEXT, TARGET_RESOLVER, Map.of(),
                line, context, caster.player, targets, 0, gate, null);
        execution.start();
        return execution.result();
    }

    private static ActionLine manualLine(List<ActionStage> stages) {
        return new ActionLine(
                "demo/manual", "", "manual", "none", "", false, 0L, 0L, 0, "",
                ActionTarget.self(), stages, stages.size());
    }

    private static ActionTestDoubles.RecordingPlayer caster() {
        return ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 12.0D, 20.0D, 14, 5, false, true, "world_nether");
    }

    // ── 阶段目录与编译 ────────────────────────────────────────────────────────

    @Test
    void stageCatalogRegistersConditionAndSetVar() {
        assertEquals(24, CATALOG.descriptors().size());
        assertTrue(CATALOG.supports("condition"));
        assertTrue(CATALOG.supports("set-var"));
        assertFalse(CATALOG.custom("condition"));
        assertFalse(CATALOG.custom("set-var"));
        assertNotNull(CATALOG.find("condition"));
        assertNotNull(CATALOG.find("set-var"));
        assertEquals(Set.of("condition"), CATALOG.find("condition").requiredParameters());
        assertEquals(Set.of("name", "value"), CATALOG.find("set-var").requiredParameters());
    }

    @Test
    void compilesConditionWithThenElseAndAlias() {
        ActionLine line = compile(compilerWithScript(),
                condition("combo >= 1",
                        List.of(setVar("combo", "combo + 1"), messageStage("then")),
                        List.of(messageStage("else"))));
        assertEquals(1, line.stages().size());
        assertEquals(4, line.stageCount());
        ActionStage branch = line.stages().get(0);
        assertEquals("condition", branch.type());
        assertEquals("combo >= 1", branch.string("condition", ""));
        assertEquals(2, branch.children().size());
        assertEquals(1, branch.elseChildren().size());
        assertEquals("set-var", branch.children().get(0).type());
        assertEquals("message", branch.elseChildren().get(0).type());
        assertFalse(branch.parameters().containsKey("then"));
        assertFalse(branch.parameters().containsKey("else"));

        ActionLine alias = compile(compilerWithScript(),
                map("condition", map(
                        "condition", true,
                        "pipeline", List.of(messageStage("alias")))));
        ActionStage aliasStage = alias.stages().get(0);
        assertEquals(1, aliasStage.children().size());
        assertTrue(aliasStage.elseChildren().isEmpty());
    }

    @Test
    void conditionShapeDiagnostics() {
        List<ActionDiagnostic> noThen = diagnose(compilerWithScript(),
                condition("combo == 1", null, null));
        assertEquals(List.of("ACT007"), codes(noThen));
        assertEquals("pipeline[0].condition.then", noThen.get(0).path());

        List<ActionDiagnostic> thenNotList = diagnose(compilerWithScript(),
                map("condition", map("condition", "combo == 1", "then", messageStage("x"))));
        assertEquals(List.of("ACT003"), codes(thenNotList));
        assertEquals("pipeline[0].condition.then", thenNotList.get(0).path());

        List<ActionDiagnostic> elseNotList = diagnose(compilerWithScript(),
                map("condition", map("condition", "combo == 1",
                        "then", List.of(messageStage("then")),
                        "else", messageStage("x"))));
        assertEquals(List.of("ACT003"), codes(elseNotList));
        assertEquals("pipeline[0].condition.else", elseNotList.get(0).path());

        List<ActionDiagnostic> duplicate = diagnose(compilerWithScript(),
                map("condition", map("condition", "combo == 1",
                        "then", List.of(messageStage("a")),
                        "pipeline", List.of(messageStage("b")))));
        assertEquals(List.of("ACT003"), codes(duplicate));
        assertEquals("pipeline[0].condition.then", duplicate.get(0).path());

        List<ActionDiagnostic> nestedUnknown = diagnose(compilerWithScript(),
                condition("combo == 1",
                        List.of(messageStage("ok")),
                        List.of(map("nope", map()))));
        assertEquals(List.of("ACT001"), codes(nestedUnknown));
        assertTrue(nestedUnknown.get(0).path().startsWith("pipeline[0].condition.else[0]"),
                nestedUnknown.get(0).path());
    }

    @Test
    void conditionExpressionDiagnosticsAndScriptDisabled() {
        List<ActionDiagnostic> missing = diagnose(compilerWithScript(),
                map("condition", map("then", List.of(messageStage("x")))));
        assertEquals(List.of("ACT002"), codes(missing));
        assertEquals("pipeline[0].condition.condition", missing.get(0).path());

        List<ActionDiagnostic> wrongType = diagnose(compilerWithScript(),
                map("condition", map("condition", 123, "then", List.of(messageStage("x")))));
        assertEquals(List.of("ACT003"), codes(wrongType));
        assertEquals("pipeline[0].condition.condition", wrongType.get(0).path());

        List<ActionDiagnostic> invalid = diagnose(compilerWithScript(),
                condition("secret > 0", List.of(messageStage("x")), null));
        assertEquals(List.of("ACT015"), codes(invalid));
        assertEquals("pipeline[0].condition.condition", invalid.get(0).path());
        assertTrue(invalid.get(0).message().contains("SCRIPT_UNKNOWN_VARIABLE"), invalid.get(0).message());

        List<ActionDiagnostic> disabled = diagnose(compilerWithoutScript(),
                condition("combo == 0", List.of(messageStage("x")), null));
        assertEquals(List.of("ACT014"), codes(disabled));
        assertEquals("pipeline[0].condition.condition", disabled.get(0).path());
        assertTrue(disabled.get(0).message().contains("script"), disabled.get(0).message());

        ActionCompilerSupport disabledHook = new ActionCompilerSupport(
                CATALOG, ActionLimits.defaults(), new ScriptRequireGate(() -> null));
        assertEquals(List.of("ACT014"), codes(diagnose(disabledHook,
                condition("combo == 0", List.of(messageStage("x")), null))));
    }

    @Test
    void compilesSetVarScalarAndExpressionValues() {
        ScriptRequireGate custom = gateWithWhitelist("phase", "ready", "note");
        ActionLine line = compile(compilerWith(custom),
                setVar("combo", "combo + 1"),
                setVar("phase", 2),
                setVar("ready", true),
                setVar("note", "'ok'"));
        assertEquals(4, line.stageCount());
        for (ActionStage stage : line.stages()) {
            assertEquals("set-var", stage.type());
        }
        assertEquals("combo", line.stages().get(0).string("name", ""));
        assertEquals("combo + 1", line.stages().get(0).string("value", ""));
        assertEquals("2", line.stages().get(1).string("value", ""));
        assertEquals("true", line.stages().get(2).string("value", ""));
        assertEquals("'ok'", line.stages().get(3).string("value", ""));
    }

    @Test
    void setVarDiagnosticsCoverShapeWhitelistReadonlyAndScriptDisabled() {
        List<ActionDiagnostic> missing = diagnose(compilerWithScript(), map("set-var", map()));
        assertEquals(2, missing.size());
        assertEquals(List.of("ACT002", "ACT002"), codes(missing));
        assertTrue(paths(missing).contains("pipeline[0].set-var.name"), paths(missing).toString());
        assertTrue(paths(missing).contains("pipeline[0].set-var.value"), paths(missing).toString());

        List<ActionDiagnostic> badNameType = diagnose(compilerWithScript(),
                map("set-var", map("name", 7, "value", "1")));
        assertEquals(List.of("ACT003"), codes(badNameType));
        assertEquals("pipeline[0].set-var.name", badNameType.get(0).path());

        List<ActionDiagnostic> badValueType = diagnose(compilerWithScript(),
                map("set-var", map("name", "combo", "value", List.of("a"))));
        assertEquals(List.of("ACT003"), codes(badValueType));
        assertEquals("pipeline[0].set-var.value", badValueType.get(0).path());

        List<ActionDiagnostic> badExpr = diagnose(compilerWithScript(), setVar("combo", "1 +"));
        assertEquals(List.of("ACT015"), codes(badExpr));
        assertEquals("pipeline[0].set-var.value", badExpr.get(0).path());
        assertTrue(badExpr.get(0).message().contains("SCRIPT_SYNTAX"), badExpr.get(0).message());

        List<ActionDiagnostic> unknownTarget = diagnose(compilerWithScript(), setVar("secret", "1"));
        assertEquals(List.of("ACT016"), codes(unknownTarget));
        assertEquals("pipeline[0].set-var.name", unknownTarget.get(0).path());
        assertTrue(unknownTarget.get(0).message().contains("secret"), unknownTarget.get(0).message());
        assertTrue(unknownTarget.get(0).message().contains("白名单"), unknownTarget.get(0).message());

        List<ActionDiagnostic> readonlyTarget = diagnose(compilerWithScript(), setVar("health", "1"));
        assertEquals(List.of("ACT016"), codes(readonlyTarget));
        assertEquals("pipeline[0].set-var.name", readonlyTarget.get(0).path());
        assertTrue(readonlyTarget.get(0).message().contains("只读"), readonlyTarget.get(0).message());

        List<ActionDiagnostic> readonlyEnergy = diagnose(compilerWithScript(), setVar("energy", "1"));
        assertEquals(List.of("ACT016"), codes(readonlyEnergy));

        List<ActionDiagnostic> disabled = diagnose(compilerWithoutScript(), setVar("combo", "1"));
        assertEquals(List.of("ACT014"), codes(disabled));
        assertEquals("pipeline[0].set-var", disabled.get(0).path());
        assertTrue(disabled.get(0).message().contains("script"), disabled.get(0).message());

        List<ActionDiagnostic> nested = diagnose(compilerWithScript(),
                condition("combo == 0",
                        List.of(setVar("health", "1")),
                        null));
        assertEquals(List.of("ACT016"), codes(nested));
        assertEquals("pipeline[0].condition.then[0].set-var.name", nested.get(0).path());
    }

    @Test
    void customWhitelistVariableCanBeWrittenAndRead() {
        ScriptRequireGate custom = gateWithWhitelist("phase");
        ActionLine line = compile(compilerWith(custom),
                setVar("phase", "'ready'"),
                condition("phase == 'ready'",
                        List.of(messageStage("custom-ok")),
                        List.of(messageStage("custom-bad"))));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster, context(caster.id, Map.of()), custom);
        assertTrue(result.success(), result.message());
        assertTrue(caster.messages.contains("custom-ok"));
        assertFalse(caster.messages.contains("custom-bad"));
    }

    // ── 运行期：分支 ──────────────────────────────────────────────────────────

    @Test
    void conditionTrueRunsThenAndSkipsElse() {
        ActionLine line = compile(compilerWithScript(),
                condition("combo == 1",
                        List.of(messageStage("then")),
                        List.of(messageStage("else"))));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster, context(caster.id, Map.of("combo", 1)));
        assertTrue(result.success(), result.message());
        assertEquals(List.of("then"), caster.messages);
        assertTrue(result.trace().contains("condition true: combo == 1"), result.trace().toString());
        assertFalse(result.trace().toString().contains("condition false"));
    }

    @Test
    void conditionFalseRunsElseAndEmptyElseSkipsThenContinues() {
        ActionLine withElse = compile(compilerWithScript(),
                condition("combo == 1",
                        List.of(messageStage("then")),
                        List.of(messageStage("else"))));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(withElse, caster, context(caster.id, Map.of("combo", 0)));
        assertTrue(result.success(), result.message());
        assertEquals(List.of("else"), caster.messages);
        assertTrue(result.trace().contains("condition false: combo == 1"), result.trace().toString());

        ActionLine noElse = compile(compilerWithScript(),
                condition("combo == 1", List.of(messageStage("then")), null),
                messageStage("after"));
        ActionTestDoubles.RecordingPlayer second = caster();
        ActionResult skipped = run(noElse, second, context(second.id, Map.of("combo", 0)));
        assertTrue(skipped.success(), skipped.message());
        assertEquals(List.of("after"), second.messages);
        assertTrue(skipped.trace().contains("condition false: combo == 1"));
    }

    @Test
    void nestedConditionBranchesAndNestedRepeatShareScope() {
        ScriptRequireGate custom = gateWithWhitelist("marker");
        ActionLine line = compile(compilerWith(custom),
                setVar("combo", 0),
                map("repeat", map("times", 3, "pipeline", List.of(
                        condition("combo < 3",
                                List.of(setVar("combo", "combo + 1")),
                                List.of(setVar("combo", "99")))))),
                condition("combo == 3",
                        List.of(
                                setVar("marker", "'outer'"),
                                condition("combo == 0",
                                        List.of(setVar("marker", "'bad'")),
                                        List.of(setVar("marker", "'nested-else'")))),
                        List.of(messageStage("wrong"))),
                messageStage("combo={combo} marker={marker}"));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster, context(caster.id, Map.of()), custom);
        assertTrue(result.success(), result.message());
        assertEquals(List.of("combo=3 marker=nested-else"), caster.messages);
        String trace = result.trace().toString();
        assertTrue(trace.contains("set-var combo=1"), trace);
        assertTrue(trace.contains("set-var combo=2"), trace);
        assertTrue(trace.contains("set-var combo=3"), trace);
        assertTrue(trace.contains("condition false: combo == 0"), trace);
        assertTrue(trace.contains("set-var marker=nested-else"), trace);
        assertFalse(trace.contains("set-var combo=99"), trace);
        assertFalse(trace.contains("set-var marker=bad"), trace);
    }

    // ── 运行期：赋值、占位符与作用域隔离 ──────────────────────────────────────

    @Test
    void setVarSupportsNumberStringBooleanAndPlaceholders() {
        ScriptRequireGate custom = gateWithWhitelist("note", "flag");
        ActionLine line = compile(compilerWith(custom),
                setVar("combo", "combo + 1"),
                setVar("note", "'ready'"),
                setVar("flag", "combo >= 3"),
                messageStage("combo={combo} note={note} flag={flag}"),
                condition("flag && note == 'ready' && combo == 3",
                        List.of(messageStage("ok")),
                        List.of(messageStage("bad"))));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster, context(caster.id, Map.of("combo", 2)), custom);
        assertTrue(result.success(), result.message());
        assertEquals(List.of("combo=3 note=ready flag=true", "ok"), caster.messages);
        assertTrue(result.trace().contains("set-var combo=3"), result.trace().toString());
        assertTrue(result.trace().contains("set-var note=ready"), result.trace().toString());
        assertTrue(result.trace().contains("set-var flag=true"), result.trace().toString());
    }

    @Test
    void placeholderPrecedenceKeepsContextAndBuiltinWins() {
        ScriptRequireGate custom = gateWithWhitelist("player", "note", "p");
        ActionLine line = compile(compilerWith(custom),
                setVar("player", "'fake'"),
                setVar("note", "'val'"),
                setVar("p", "'var'"),
                messageStage("{player}|{note}|{p}"));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster,
                context(caster.id, Map.of(), Map.of("p", "ctx")), custom);
        assertTrue(result.success(), result.message());
        assertEquals(List.of("Tester|val|ctx"), caster.messages);
    }

    @Test
    void scopeIsIsolatedBetweenExecutionsAndContextStaysImmutable() {
        ActionLine line = compile(compilerWithScript(),
                setVar("combo", "combo + 1"),
                messageStage("combo={combo}"),
                condition("combo == 1",
                        List.of(messageStage("fresh")),
                        List.of(messageStage("leaked"))));
        Map<String, Object> original = new LinkedHashMap<>();
        original.put("combo", 0);
        ActionContext shared = context(UUID.randomUUID(), original);
        ActionTestDoubles.RecordingPlayer first = ActionTestDoubles.player(
                shared.casterId(), "First", 12.0D, 20.0D, 14, 5, false, true, "world_nether");
        ActionTestDoubles.RecordingPlayer second = ActionTestDoubles.player(
                shared.casterId(), "Second", 12.0D, 20.0D, 14, 5, false, true, "world_nether");

        ActionResult one = run(line, first, shared);
        ActionResult two = run(line, second, shared);
        assertTrue(one.success(), one.message());
        assertTrue(two.success(), two.message());
        assertEquals(List.of("combo=1", "fresh"), first.messages);
        assertEquals(List.of("combo=1", "fresh"), second.messages);
        assertEquals(1L, one.trace().stream().filter("set-var combo=1"::equals).count());
        assertEquals(1L, two.trace().stream().filter("set-var combo=1"::equals).count());
        assertEquals(0, ((Number) shared.variables().get("combo")).intValue());
        assertEquals(0, ((Number) original.get("combo")).intValue());
        assertTrue(shared.placeholders().isEmpty());
    }

    // ── 运行期：require 联动与前置预检可见性 ────────────────────────────────────

    @Test
    void requireAfterSetVarSeesRuntimeValueAndPrecheckSeesContextOnly() {
        ActionLine valid = compile(compilerWithScript(),
                map("require", map("condition", "combo == 0")),
                setVar("combo", "1"),
                map("require", map("condition", "combo == 1")));

        ActionTestDoubles.RecordingPlayer caster = caster();
        List<ActionStage> leading = SimpleActionRunner.leadingRequires(valid.stages());
        assertEquals(1, leading.size());
        assertNull(SimpleActionRunner.precheckRequires(
                gate(), leading, context(caster.id, Map.of("combo", 0)), caster.player, List.of(), null));
        ActionResult blocked = SimpleActionRunner.precheckRequires(
                gate(), leading, context(caster.id, Map.of("combo", 5)), caster.player, List.of(), null);
        assertNotNull(blocked);
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, blocked.failure());
        assertEquals("条件不满足：combo == 0", blocked.message());
        assertEquals(List.of("require blocked: combo == 0"), blocked.trace());

        ActionResult ok = run(valid, caster, context(caster.id, Map.of("combo", 0)));
        assertTrue(ok.success(), ok.message());
        String trace = ok.trace().toString();
        assertTrue(trace.contains("set-var combo=1"), trace);
        assertTrue(trace.contains("require ok: combo == 1"), trace);

        ActionTestDoubles.RecordingPlayer skipped = caster();
        ActionResult runtimeBlocked = run(valid, skipped, context(skipped.id, Map.of("combo", 5)));
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, runtimeBlocked.failure());
        assertFalse(runtimeBlocked.trace().toString().contains("set-var"), runtimeBlocked.trace().toString());
    }

    @Test
    void requireAfterSetVarCanFailWithCustomMessage() {
        ActionLine line = compile(compilerWithScript(),
                setVar("combo", "combo + 1"),
                map("require", map("condition", "combo >= 3", "message", "连击不足")));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster, context(caster.id, Map.of("combo", 1)));
        assertFalse(result.success());
        assertEquals(ActionFailure.REQUIREMENT_NOT_MET, result.failure());
        assertEquals("连击不足", result.message());
        assertTrue(result.trace().contains("set-var combo=2"), result.trace().toString());
        assertTrue(result.trace().contains("require blocked: combo >= 3"), result.trace().toString());
    }

    // ── 运行期：求值错误、continue-on-error 与绕过编译器的防御 ────────────────

    @Test
    void conditionEvaluationFailureRespectsContinueOnError() {
        ActionLine line = compile(compilerWithScript(),
                condition("combo > 0",
                        List.of(messageStage("then")),
                        List.of(messageStage("else"))),
                messageStage("after"));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult failed = run(line, caster, context(caster.id, Map.of()));
        assertFalse(failed.success());
        assertEquals(ActionFailure.STAGE_FAILED, failed.failure());
        assertTrue(failed.message().contains("阶段 condition 失败"), failed.message());
        assertTrue(failed.message().contains("SCRIPT_MISSING_VARIABLE"), failed.message());
        assertTrue(caster.messages.isEmpty());

        ActionLine ignoredLine = compile(compilerWithScript(),
                map("condition", map(
                        "condition", "combo > 0",
                        "then", List.of(messageStage("then")),
                        "else", List.of(messageStage("else"))),
                        "continue-on-error", true),
                messageStage("after"));
        ActionTestDoubles.RecordingPlayer second = caster();
        ActionResult ignored = run(ignoredLine, second, context(second.id, Map.of()));
        assertTrue(ignored.success(), ignored.message());
        assertEquals(List.of("after"), second.messages);
        assertTrue(ignored.trace().stream().anyMatch(lineText ->
                lineText.contains("stage#1 condition failed (ignored)")), ignored.trace().toString());
    }

    @Test
    void conditionNonBooleanResultFailsWithScriptType() {
        ActionLine line = compile(compilerWithScript(),
                condition("combo + 1", List.of(messageStage("then")), null));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult result = run(line, caster, context(caster.id, Map.of("combo", 1)));
        assertFalse(result.success());
        assertEquals(ActionFailure.STAGE_FAILED, result.failure());
        assertTrue(result.message().contains("SCRIPT_TYPE"), result.message());
        assertTrue(caster.messages.isEmpty());
    }

    @Test
    void setVarEvaluationFailureRespectsContinueOnErrorAndDoesNotWrite() {
        ActionLine failedLine = compile(compilerWithScript(),
                setVar("combo", "combo + 1"),
                messageStage("after"));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult failed = run(failedLine, caster, context(caster.id, Map.of()));
        assertFalse(failed.success());
        assertEquals(ActionFailure.STAGE_FAILED, failed.failure());
        assertTrue(failed.message().contains("阶段 set-var 失败"), failed.message());
        assertTrue(failed.message().contains("SCRIPT_MISSING_VARIABLE"), failed.message());
        assertTrue(caster.messages.isEmpty());

        ActionLine ignoredLine = compile(compilerWithScript(),
                map("set-var", map("name", "combo", "value", "combo + 1"), "continue-on-error", true),
                messageStage("combo-missing={combo}"));
        ActionTestDoubles.RecordingPlayer second = caster();
        ActionResult ignored = run(ignoredLine, second, context(second.id, Map.of()));
        assertTrue(ignored.success(), ignored.message());
        assertEquals(List.of("combo-missing={combo}"), second.messages);
        assertFalse(ignored.trace().stream().anyMatch(lineText -> lineText.startsWith("set-var ")),
                ignored.trace().toString());
    }

    @Test
    void runtimeDefenseRejectsBuiltinOrNonWhitelistedTargetsAndMissingGate() {
        ActionLine readonly = manualLine(List.of(new ActionStage(
                "set-var", Map.of("name", "health", "value", "1"), List.of(), List.of(), false)));
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionResult blocked = run(readonly, caster, context(caster.id, Map.of()));
        assertFalse(blocked.success());
        assertEquals(ActionFailure.STAGE_FAILED, blocked.failure());
        assertTrue(blocked.message().contains("不可写"), blocked.message());
        assertTrue(blocked.message().contains("health"), blocked.message());

        ActionLine unknown = manualLine(List.of(new ActionStage(
                "set-var", Map.of("name", "secret", "value", "1"), List.of(), List.of(), false)));
        ActionResult unknownTarget = run(unknown, caster, context(caster.id, Map.of()));
        assertEquals(ActionFailure.STAGE_FAILED, unknownTarget.failure());
        assertTrue(unknownTarget.message().contains("不可写"), unknownTarget.message());

        ActionLine noGate = manualLine(List.of(new ActionStage(
                "condition", Map.of("condition", "combo == 1"), List.of(), List.of(), false)));
        ActionResult gateMissing = run(noGate, caster, context(caster.id, Map.of("combo", 1)), null);
        assertFalse(gateMissing.success());
        assertEquals(ActionFailure.STAGE_FAILED, gateMissing.failure());
        assertTrue(gateMissing.message().contains("script 模块未启用"), gateMissing.message());
    }
}
