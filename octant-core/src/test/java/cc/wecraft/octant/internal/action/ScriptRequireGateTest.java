package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * require 门槛桥单测：编译校验、白名单过滤、角色/目标/业务变量注入、
 * 无目标中性值、阻断文案与求值错误传播。
 */
class ScriptRequireGateTest {

    private static final Set<String> DEFAULT_WHITELIST = Set.copyOf(ScriptSettings.DEFAULT_WHITELIST);

    private static SimpleExpressionEngine engine() {
        return new SimpleExpressionEngine(ExpressionLimits.defaults(), DEFAULT_WHITELIST);
    }

    private static ScriptRequireGate gate() {
        SimpleExpressionEngine engine = engine();
        return new ScriptRequireGate(() -> engine);
    }

    private static ActionStage require(String condition) {
        return new ActionStage("require", Map.of("condition", condition), List.of(), false);
    }

    private static ActionStage require(String condition, String message) {
        return new ActionStage("require", Map.of("condition", condition, "message", message), List.of(), false);
    }

    private static ActionTestDoubles.RecordingPlayer caster(double health, double maxHealth) {
        return ActionTestDoubles.player(UUID.randomUUID(), "Tester", health, maxHealth, 12, 7, true, false, "world_nether");
    }

    private static LivingEntity zombie() {
        return ActionTestDoubles.living(UUID.randomUUID(), EntityType.ZOMBIE, 5.0D, 20.0D, Set.of("boss", "elite"));
    }

    private static ActionContext context(Map<String, Object> variables) {
        return new ActionContext(UUID.randomUUID(), null, "world_nether", "right-click", Map.of(), variables);
    }

    @Test
    void availabilityAndCompileValidation() {
        ScriptRequireGate disabled = new ScriptRequireGate(() -> null);
        assertFalse(disabled.available());
        String disabledReason = disabled.validate("health > 0");
        assertTrue(disabledReason.startsWith("SCRIPT_DISABLED"), disabledReason);
        assertThrows(IllegalStateException.class,
                () -> disabled.failureReason(require("health > 0"), context(Map.of()), caster(10, 20).player, List.of(), null));

        SimpleExpressionEngine engine = engine();
        ScriptRequireGate enabled = new ScriptRequireGate(() -> engine);
        assertTrue(enabled.available());
        assertNull(enabled.validate("health_percent < 0.3 && target_exists"));
        String unknown = enabled.validate("secret > 0");
        assertTrue(unknown.contains("SCRIPT_UNKNOWN_VARIABLE"), unknown);
        assertTrue(unknown.contains("@"), unknown);
        String syntax = enabled.validate("1 +");
        assertTrue(syntax.contains("SCRIPT_SYNTAX"), syntax);
        String arity = enabled.validate("min(1)");
        assertTrue(arity.contains("SCRIPT_ARITY"), arity);
    }

    @Test
    void injectsCasterTargetAndBusinessVariables() {
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);
        LivingEntity target = zombie();
        ActionTestDoubles.Energy energy = new ActionTestDoubles.Energy(42.0D);
        ExpressionContext built = ScriptRequireGate.buildContext(
                DEFAULT_WHITELIST, context(Map.of("combo", 3)), caster.player, List.of(target), energy);

        assertEquals(10.0D, built.get("health"));
        assertEquals(20.0D, built.get("max_health"));
        assertEquals(0.5D, built.get("health_percent"));
        assertEquals(12.0D, built.get("food"));
        assertEquals(7.0D, built.get("level"));
        assertEquals(true, built.get("sneaking"));
        assertEquals(false, built.get("on_ground"));
        assertEquals("world_nether", built.get("world"));
        assertEquals("right-click", built.get("trigger"));
        assertEquals(true, built.get("target_exists"));
        assertEquals(5.0D, built.get("target_health"));
        assertEquals(20.0D, built.get("target_max_health"));
        assertEquals(0.25D, built.get("target_health_percent"));
        assertEquals("zombie", built.get("target_type"));
        assertEquals(Set.of("boss", "elite"), new HashSet<>((List<?>) built.get("target_tags")));
        assertEquals(42.0D, built.get("energy"));
        assertEquals(3.0D, built.get("combo"));
        assertEquals(17, built.variables().size());
    }

    @Test
    void energyPrefersContextVariableThenProvider() {
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);
        ActionTestDoubles.Energy provider = new ActionTestDoubles.Energy(42.0D);

        ExpressionContext fromProvider = ScriptRequireGate.buildContext(
                DEFAULT_WHITELIST, context(Map.of()), caster.player, List.of(), provider);
        assertEquals(42.0D, fromProvider.get("energy"));

        ExpressionContext fromContext = ScriptRequireGate.buildContext(
                DEFAULT_WHITELIST, context(Map.of("energy", 7)), caster.player, List.of(), provider);
        assertEquals(7.0D, fromContext.get("energy"));

        ExpressionContext neither = ScriptRequireGate.buildContext(
                DEFAULT_WHITELIST, context(Map.of()), caster.player, List.of(), null);
        assertFalse(neither.contains("energy"), "上下文与 provider 都没有时不注入 energy");
    }

    @Test
    void missingTargetUsesNeutralValues() {
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);
        ExpressionContext built = ScriptRequireGate.buildContext(
                DEFAULT_WHITELIST, context(Map.of()), caster.player, List.of(), null);
        assertEquals(false, built.get("target_exists"));
        assertEquals(0.0D, built.get("target_health"));
        assertEquals(0.0D, built.get("target_max_health"));
        assertEquals(0.0D, built.get("target_health_percent"));
        assertEquals("", built.get("target_type"));
        assertEquals(List.of(), built.get("target_tags"));

        ScriptRequireGate gate = gate();
        assertNull(gate.failureReason(
                require("!target_exists && target_type == '' && target_health == 0 && target_health_percent == 0 && !contains(target_tags, 'boss')"),
                context(Map.of()), caster.player, List.of(), null));
    }

    @Test
    void evaluatesConditionsAndBuildsMessages() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);
        LivingEntity target = zombie();

        String passing = "health_percent == 0.5 && target_exists && target_type == 'zombie' "
                + "&& contains(target_tags, 'boss') && level >= 5 && sneaking && !on_ground "
                + "&& trigger == 'right-click' && world == 'world_nether'";
        assertNull(gate.failureReason(require(passing), context(Map.of()), caster.player, List.of(target), null));

        String failing = "health_percent < 0.3";
        assertEquals("条件不满足：" + failing,
                gate.failureReason(require(failing), context(Map.of()), caster.player, List.of(target), null));
        assertEquals("生命须低于30%",
                gate.failureReason(require(failing, "生命须低于30%"), context(Map.of()), caster.player, List.of(target), null));
        assertEquals("生命须低于30%",
                gate.failureReason(require(failing, "  生命须低于30%  "), context(Map.of()), caster.player, List.of(target), null));

        ActionTestDoubles.Energy provider = new ActionTestDoubles.Energy(15.0D);
        assertNull(gate.failureReason(
                require("energy >= 10 && energy < 20"), context(Map.of()), caster.player, List.of(target), provider));
        assertEquals("能量不足",
                gate.failureReason(require("energy >= 20", "能量不足"), context(Map.of()), caster.player, List.of(target), provider));
    }

    @Test
    void contextCanSupplyWhitelistedBusinessVariables() {
        SimpleExpressionEngine engine = new SimpleExpressionEngine(
                ExpressionLimits.defaults(), Set.of("health", "combo", "phase"));
        ScriptRequireGate gate = new ScriptRequireGate(() -> engine);
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);

        // combo 缺失时，引用它会在运行期报 MISSING_VARIABLE。
        ExpressionException missing = assertThrows(ExpressionException.class,
                () -> gate.failureReason(require("combo >= 2"), context(Map.of()), caster.player, List.of(), null));
        assertEquals("SCRIPT_MISSING_VARIABLE", missing.code());

        assertNull(gate.failureReason(require("health > 5 && combo == 3 && phase == 'burst'"),
                context(Map.of("combo", 3, "phase", "burst")), caster.player, List.of(), null));

        // 不在白名单里的上下文变量不会进入表达式上下文。
        ExpressionContext built = ScriptRequireGate.buildContext(
                Set.of("health"), context(Map.of("combo", 3, "health", 999)), caster.player, List.of(), null);
        assertEquals(Set.of("health"), built.variables().keySet());
        assertEquals(10.0D, built.get("health"), "内置变量优先于上下文同名键");
    }

    @Test
    void runtimeTypeErrorsPropagate() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> gate.failureReason(require("health + true > 0"), context(Map.of()), caster.player, List.of(), null));
        assertEquals("SCRIPT_TYPE", error.code());
    }

    @Test
    void blankConditionIsRejectedAtRuntime() {
        ScriptRequireGate gate = gate();
        ActionTestDoubles.RecordingPlayer caster = caster(10.0D, 20.0D);
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> gate.failureReason(require("   "), context(Map.of()), caster.player, List.of(), null));
        assertEquals("SCRIPT_SYNTAX", error.code());
    }

    @Test
    void staticBuiltinListCoversDefaultWhitelistMinusBusinessCombo() {
        for (String name : ScriptSettings.DEFAULT_WHITELIST) {
            if ("combo".equals(name)) {
                assertFalse(ScriptRequireGate.isBuiltinVariable(name));
            } else {
                assertTrue(ScriptRequireGate.isBuiltinVariable(name), name);
            }
        }
    }
}
