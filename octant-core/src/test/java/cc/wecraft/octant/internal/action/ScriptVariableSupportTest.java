package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.api.script.ExpressionValue;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;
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
 * {@link ScriptRequireGate} 的轮 7 扩展单测：可写目标校验、编译期表达式校验、
 * 运行期变量合并优先序与求值错误。
 */
class ScriptVariableSupportTest {

    private static SimpleExpressionEngine engine(List<String> whitelist) {
        return new SimpleExpressionEngine(ExpressionLimits.defaults(), Set.copyOf(whitelist));
    }

    private static ScriptRequireGate gate() {
        return new ScriptRequireGate(() -> engine(ScriptSettings.DEFAULT_WHITELIST));
    }

    private static ActionTestDoubles.RecordingPlayer caster() {
        return ActionTestDoubles.player(
                UUID.randomUUID(), "Tester", 15.0D, 20.0D, 12, 7, false, true, "world_nether");
    }

    private static ActionContext context(UUID id, Map<String, Object> variables) {
        return new ActionContext(id, null, "world_nether", "right-click", Map.of(), variables);
    }

    @Test
    void validateWriteTargetAllowsWhitelistedBusinessAndRejectsBuiltinOrUnknown() {
        ScriptRequireGate gate = gate();
        assertNull(gate.validateWriteTarget("combo"));
        assertTrue(gate.writable("combo"));

        for (String builtin : List.of(
                "health", "max_health", "health_percent", "food", "level", "sneaking", "on_ground",
                "world", "trigger", "energy",
                "target_exists", "target_health", "target_max_health", "target_health_percent",
                "target_type", "target_tags")) {
            String problem = gate.validateWriteTarget(builtin);
            assertNotNull(problem, builtin);
            assertTrue(problem.contains("只读"), builtin + " -> " + problem);
            assertFalse(gate.writable(builtin), builtin);
        }

        String unknown = gate.validateWriteTarget("secret");
        assertNotNull(unknown);
        assertTrue(unknown.contains("白名单"), unknown);
        assertFalse(gate.writable("secret"));

        assertNotNull(gate.validateWriteTarget("  "));
    }

    @Test
    void validateWriteTargetUsesCurrentWhitelistAndDisabledEngine() {
        ScriptRequireGate custom = new ScriptRequireGate(() -> engine(
                List.of("combo", "phase")));
        assertNull(custom.validateWriteTarget("phase"));
        assertTrue(custom.writable("phase"));
        assertFalse(custom.writable("health"));

        ScriptRequireGate disabled = new ScriptRequireGate(() -> null);
        assertFalse(disabled.available());
        assertEquals("SCRIPT_DISABLED script 模块未启用", disabled.validateWriteTarget("combo"));
        assertFalse(disabled.writable("combo"));
        assertThrows(IllegalStateException.class, () -> disabled.evaluate(
                "1", context(UUID.randomUUID(), Map.of()), Map.of(),
                caster().player, List.of(), null));
    }

    @Test
    void buildContextMergesRuntimeOverridesButBuiltinsStayLive() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster();
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("combo", 4.0D);
        runtime.put("health", 999.0D);
        runtime.put("secret", "ignored");

        ExpressionContext built = ScriptRequireGate.buildContext(
                gateVariables(gate), context(caster.id, Map.of("combo", 1, "secret", "ctx")),
                runtime, caster.player, List.of(), null);
        assertEquals(4.0D, built.variables().get("combo"));
        assertFalse(built.variables().containsKey("secret"), built.variables().toString());
        // 内置生命值来自代理玩家当前状态（15/20），不能被运行期同名变量覆盖。
        assertEquals(15.0D, built.variables().get("health"));
        assertEquals(0.75D, built.variables().get("health_percent"));
        assertEquals("world_nether", built.variables().get("world"));
        assertEquals("right-click", built.variables().get("trigger"));
        assertTrue(runtime.containsKey("combo"));
    }

    @Test
    void buildContextEnergyAndTargetFallbacksRemainUnchanged() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionEnergyProvider provider = new ActionTestDoubles.Energy(33.0D);
        Set<String> vars = gateVariables(gate);

        ExpressionContext fromProvider = ScriptRequireGate.buildContext(
                vars, context(caster.id, Map.of()), Map.of(), caster.player, List.of(), provider);
        assertEquals(33.0D, fromProvider.variables().get("energy"));
        assertEquals(false, fromProvider.variables().get("target_exists"));
        assertEquals("", fromProvider.variables().get("target_type"));
        assertEquals(0.0D, fromProvider.variables().get("target_health"));

        ExpressionContext fromRuntime = ScriptRequireGate.buildContext(
                vars, context(caster.id, Map.of("energy", 12.0D)), Map.of("energy", 7.0D),
                caster.player, List.of(), provider);
        assertEquals(7.0D, fromRuntime.variables().get("energy"));
    }

    @Test
    void evaluateReturnsTypedValuesAndMissingVariableThrows() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionContext context = context(caster.id, Map.of("combo", 2));
        ExpressionValue number = gate.evaluate(
                "combo + 1", context, Map.of(), caster.player, List.of(), null);
        assertTrue(number.isNumber());
        assertEquals(3.0D, number.asNumber());

        ExpressionValue merged = gate.evaluate(
                "combo + 1", context, Map.of("combo", 10.0D), caster.player, List.of(), null);
        assertEquals(11.0D, merged.asNumber());

        ExpressionValue bool = gate.evaluate(
                "combo >= 2", context, Map.of(), caster.player, List.of(), null);
        assertTrue(bool.isBoolean());
        assertTrue(bool.asBoolean());

        ExpressionValue text = gate.evaluate(
                "'ok'", context, Map.of(), caster.player, List.of(), null);
        assertTrue(text.isString());
        assertEquals("ok", text.asString());

        ExpressionException missing = assertThrows(ExpressionException.class, () -> gate.evaluate(
                "combo + 1", context(caster.id, Map.of()), Map.of(),
                caster.player, List.of(), null));
        assertEquals("SCRIPT_MISSING_VARIABLE", missing.code());

        ExpressionException type = assertThrows(ExpressionException.class, () -> gate.test(
                "combo + 1", context, Map.of(), caster.player, List.of(), null));
        assertEquals("SCRIPT_TYPE", type.code());
    }

    @Test
    void failureReasonSeesRuntimeVariablesWhileLegacyOverloadDoesNot() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster();
        ActionContext context = context(caster.id, Map.of("combo", 0));
        ActionStage stage = new ActionStage(
                "require", Map.of("condition", "combo == 2"), List.of(), false);

        assertNotNull(gate.failureReason(stage, context, caster.player, List.of(), null));
        assertNull(gate.failureReason(stage, context, Map.of("combo", 2.0D),
                caster.player, List.of(), null));
        assertEquals("条件不满足：combo == 2",
                gate.failureReason(stage, context, caster.player, List.of(), null));

        ActionStage withMessage = new ActionStage(
                "require", Map.of("condition", "combo == 2", "message", "连击不足"),
                List.of(), false);
        assertEquals("连击不足", gate.failureReason(
                withMessage, context, caster.player, List.of(), null));
    }

    private static Set<String> gateVariables(ScriptRequireGate gate) {
        return engine(ScriptSettings.DEFAULT_WHITELIST).variables();
    }
}
