package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionDefinition;
import cc.wecraft.octant.api.action.ActionDiagnostic;
import cc.wecraft.octant.api.action.ActionException;
import cc.wecraft.octant.api.action.ActionLine;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.action.ActionTarget;
import cc.wecraft.octant.api.action.StageDescriptor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 动作编译器（{@link ActionCompilerSupport}）的纯 JVM 单测：正常编译、
 * ACT001–ACT013 全部诊断码、多诊断一次收集、行号回退、上限与阶段目录。
 */
class ActionCompilerSupportTest {

    private static final StageCatalog CATALOG = new StageCatalog();
    private static final ActionCompilerSupport COMPILER =
            new ActionCompilerSupport(CATALOG, ActionLimits.defaults());

    // ── 构造辅助 ──────────────────────────────────────────────────────────────

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static ActionDefinition skill(Map<String, Object> document) {
        return new ActionDefinition("demo/test-skill", "", "test.yml", document);
    }

    private static ActionLine compile(Map<String, Object> document) {
        return COMPILER.compile(skill(document));
    }

    private static List<ActionDiagnostic> diagnose(Map<String, Object> document) {
        return COMPILER.diagnose(skill(document));
    }

    private static Map<String, Object> pipelineOf(Object... stages) {
        return map("pipeline", List.of(stages));
    }

    private static List<String> codes(List<ActionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ActionDiagnostic::code).toList();
    }

    private static List<String> paths(List<ActionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ActionDiagnostic::path).toList();
    }

    // ── 正常编译 ──────────────────────────────────────────────────────────────

    @Test
    void compilesFullDocumentIntoActionLine() {
        Map<String, Object> document = map(
                "namespace", "veyra",
                "trigger", "on-right-click",
                "cost", map("cooldown", "3s", "energy", 40, "permission", " octant.skill.ember "),
                "target", map("type", "nearby", "range", 10, "radius", 2.5, "max-targets", 4,
                        "through-wall", true, "allow-empty", false, "center", "caster"),
                "pipeline", List.of(
                        map("message", map("text", "释放焚天")),
                        map("delay", map("duration", "10t")),
                        map("damage", map("amount", 6.5)),
                        map("repeat", map("times", 2, "interval", "5t", "pipeline", List.of(
                                map("particle", map("preset", "flame-ring")),
                                map("area", map("radius", 3)))))));

        ActionLine line = compile(document);

        assertEquals("demo/test-skill", line.id());
        assertEquals("veyra", line.namespace(), "定义里 namespace 为空时回退到文档里的 namespace");
        assertEquals("test.yml", line.source());
        assertEquals("on-right-click", line.triggerType(), "字符串形式触发器只做 trim + 小写");
        assertEquals("", line.triggerItem());
        assertFalse(line.triggerSneak());
        assertEquals(0L, line.triggerIntervalTicks());
        assertEquals(60L, line.cooldownTicks());
        assertEquals(40, line.energy());
        assertEquals("octant.skill.ember", line.permission());
        assertFalse(line.timed());

        ActionTarget target = line.target();
        assertEquals("nearby", target.type());
        assertEquals(10.0D, target.range());
        assertEquals(2.5D, target.radius());
        assertEquals(4, target.maxTargets());
        assertTrue(target.throughWall());
        assertFalse(target.allowEmpty());
        assertEquals("caster", target.center());

        assertEquals(4, line.stages().size());
        assertEquals(6, line.stageCount(), "阶段总数含嵌套子阶段");

        assertEquals("message", line.stages().get(0).type());
        assertEquals("释放焚天", line.stages().get(0).string("text", ""));

        ActionStage delay = line.stages().get(1);
        assertEquals("delay", delay.type());
        assertEquals("10t", delay.parameters().get("duration"), "参数保留原样写法，时间解析在执行期");

        ActionStage damage = line.stages().get(2);
        assertEquals(6.5D, damage.number("amount", 0.0D));

        ActionStage repeat = line.stages().get(3);
        assertEquals("repeat", repeat.type());
        assertEquals(2, repeat.integer("times", 0));
        assertEquals("5t", repeat.string("interval", ""));
        assertFalse(repeat.parameters().containsKey("pipeline"), "子管线从参数表移出，放进 children");
        assertEquals(2, repeat.children().size());
        assertEquals("particle", repeat.children().get(0).type());
        assertEquals("area", repeat.children().get(1).type());
        assertEquals(6, line.stages().stream().mapToInt(s -> 1 + s.children().size()).sum(),
                "根阶段 4 个 + repeat 子阶段 2 个");
        assertEquals(line.stageCount(), line.stages().stream().mapToInt(s -> 1 + s.children().size()).sum());
    }

    @Test
    void definitionNamespaceOverridesDocumentNamespace() {
        ActionDefinition definition = new ActionDefinition(
                "demo/ember", "custom-ns", "test.yml",
                map("namespace", "doc-ns", "pipeline", List.of(map("damage", map("amount", 1)))));
        ActionLine line = COMPILER.compile(definition);
        assertEquals("custom-ns", line.namespace());
    }

    @Test
    void defaultsAppliedWhenSectionsAbsent() {
        ActionLine line = compile(pipelineOf(map("damage", map("amount", 1))));
        assertEquals("none", line.triggerType());
        assertEquals("", line.triggerItem());
        assertFalse(line.triggerSneak());
        assertEquals(0L, line.triggerIntervalTicks());
        assertEquals(0L, line.cooldownTicks());
        assertEquals(0, line.energy());
        assertEquals("", line.permission());
        assertEquals(ActionTarget.self(), line.target());
        assertEquals(1, line.stageCount());
        assertFalse(line.timed());
    }

    @Test
    void compileDoesNotMutateInputDocument() {
        Map<String, Object> particle = map("preset", "flame-ring");
        Map<String, Object> repeatParams = map("times", 2, "pipeline", List.of(map("particle", particle)));
        Map<String, Object> document = pipelineOf(map("repeat", repeatParams));

        ActionLine line = compile(document);
        assertEquals(1, line.stages().get(0).children().size());
        assertTrue(repeatParams.containsKey("pipeline"), "编译器必须复制参数表，不能改动调用方文档");
        assertTrue(particle.containsKey("preset"));
    }

    // ── 触发器 ────────────────────────────────────────────────────────────────

    @Test
    void triggerMapCanonicalisesAliasAndReadsItemSneakInterval() {
        Map<String, Object> document = pipelineOf(map("damage", map("amount", 1)));
        document.put("trigger", map("type", "ON-RIGHT-CLICK", "item", " octant:blaze-rod ",
                "sneak", "true", "interval", "500ms"));

        ActionLine line = compile(document);
        assertEquals("right-click", line.triggerType());
        assertEquals("octant:blaze-rod", line.triggerItem());
        assertTrue(line.triggerSneak());
        assertEquals(10L, line.triggerIntervalTicks());
        assertFalse(line.timed(), "非 timer 触发器即使写了 interval 也不算定时技能");
    }

    @Test
    void timerTriggerRequiresPositiveInterval() {
        Map<String, Object> stringTimer = pipelineOf(map("damage", map("amount", 1)));
        stringTimer.put("trigger", "timer");
        List<ActionDiagnostic> missing = diagnose(stringTimer);
        assertEquals(List.of("ACT013"), codes(missing));
        assertEquals(List.of("trigger.interval"), paths(missing));

        Map<String, Object> zeroInterval = pipelineOf(map("damage", map("amount", 1)));
        zeroInterval.put("trigger", map("type", "on-timer", "interval", 0));
        assertEquals(List.of("ACT013"), codes(diagnose(zeroInterval)));

        Map<String, Object> bogusInterval = pipelineOf(map("damage", map("amount", 1)));
        bogusInterval.put("trigger", map("type", "timer", "interval", "soon"));
        assertEquals(List.of("ACT003", "ACT013"), codes(diagnose(bogusInterval)));

        Map<String, Object> valid = pipelineOf(map("damage", map("amount", 1)));
        valid.put("trigger", map("type", "on-timer", "interval", "2s"));
        ActionLine line = compile(valid);
        assertEquals("timer", line.triggerType());
        assertEquals(40L, line.triggerIntervalTicks());
        assertTrue(line.timed());
    }

    @Test
    void costCooldownParsesUnitsAndReportsInvalid() {
        assertEquals(10L, cooldownTicks("500ms"));
        assertEquals(20L, cooldownTicks("1s"));
        assertEquals(2400L, cooldownTicks("2m"));
        assertEquals(3L, cooldownTicks("3t"));
        assertEquals(1L, cooldownTicks("0.4t"), "t/ms/s/m 至少 1 tick");
        assertEquals(1L, cooldownTicks("0ms"));
        assertEquals(12L, cooldownTicks(12));
        assertEquals(12L, cooldownTicks("12"));
        assertEquals(20L, cooldownTicks(" 1S "));
        assertEquals(0L, cooldownTicks(-5));

        Map<String, Object> invalid = pipelineOf(map("damage", map("amount", 1)));
        invalid.put("cost", map("cooldown", "abc"));
        List<ActionDiagnostic> diagnostics = diagnose(invalid);
        assertEquals(List.of("ACT003"), codes(diagnostics));
        assertEquals(List.of("cost.cooldown"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("无法解析时间 `abc`"));
        assertEquals(0L, diagnostics.get(0).line());
        assertTrue(diagnostics.get(0).suggestion().contains("1s"));
        assertThrows(ActionException.class, () -> compile(invalid));
    }

    private static long cooldownTicks(Object rawCooldown) {
        Map<String, Object> document = pipelineOf(map("damage", map("amount", 1)));
        document.put("cost", map("cooldown", rawCooldown));
        return compile(document).cooldownTicks();
    }

    @Test
    void duplicateTriggerAliasesAreNormalised() {
        Map<String, String> aliases = new LinkedHashMap<>();
        aliases.put("on-left-click", "left-click");
        aliases.put("ON-LEFTCLICK", "left-click");
        aliases.put("on-rightclick", "right-click");
        aliases.put("on-right-click-entity", "right-click-entity");
        aliases.put("on-rightclick-entity", "right-click-entity");
        aliases.put("on-attack", "attack");
        aliases.put("on-hit", "attack");
        aliases.put("on-break", "block-break");
        aliases.put("on-block-break", "block-break");
        aliases.put("on-place", "block-place");
        aliases.put("on-item-break", "item-break");
        aliases.put("on-consume", "consume");
        aliases.put("on-eat", "consume");
        aliases.put("on-drink", "consume");
        aliases.put("on-drop", "drop");
        aliases.put("on-pickup", "pickup");
        aliases.put("on-swap-mainhand", "swap-to-mainhand");
        aliases.put("on-swap-to-mainhand", "swap-to-mainhand");
        aliases.put("on-swap-to-offhand", "swap-to-offhand");
        aliases.put("on-sneak", "sneak");
        aliases.put("on-timer", "timer");
        aliases.put("on-damage", "damage");
        aliases.put("on-interact-block", "interact-block");
        for (Map.Entry<String, String> entry : aliases.entrySet()) {
            assertEquals(entry.getValue(), ActionTriggerTypes.canonical(entry.getKey()), entry.getKey());
        }
        assertEquals("none", ActionTriggerTypes.canonical(null));
        assertEquals("none", ActionTriggerTypes.canonical("   "));
        assertEquals("right-click", ActionTriggerTypes.canonical("  Right-Click "));
        assertEquals("custom-trigger", ActionTriggerTypes.canonical("custom-trigger"));
        assertEquals(16, ActionTriggerTypes.BUILTIN.size());
        assertEquals(16, Set.copyOf(ActionTriggerTypes.BUILTIN).size());
        for (String builtin : ActionTriggerTypes.BUILTIN) {
            assertEquals(builtin, ActionTriggerTypes.canonical(builtin), "短名应保持不变");
            assertEquals("on-" + builtin, ActionTriggerTypes.configAlias(builtin));
        }
    }

    // ── 结构诊断 ACT001 / ACT007 / ACT012 ────────────────────────────────────

    @Test
    void unknownStageReportsAct001AtStagePath() {
        Map<String, Object> document = pipelineOf(map("fly", map("speed", 3)));

        List<ActionDiagnostic> diagnostics = diagnose(document);
        assertEquals(List.of("ACT001"), codes(diagnostics));
        assertEquals(List.of("pipeline[0].fly"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("未知阶段 `fly`"));
        assertFalse(diagnostics.get(0).suggestion().isBlank());

        ActionException error = assertThrows(ActionException.class, () -> compile(document));
        assertEquals(diagnostics, error.diagnostics());
        assertEquals(diagnostics.get(0).format(), error.getMessage());
    }

    @Test
    void stageThatIsNotAMapReportsAct001() {
        List<ActionDiagnostic> diagnostics = diagnose(pipelineOf("damage"));
        assertEquals(List.of("ACT001"), codes(diagnostics));
        assertEquals(List.of("pipeline[0]"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("映射"));
    }

    @Test
    void stageWithoutTypeReportsAct001() {
        Map<String, Object> onlyContinue = new LinkedHashMap<>();
        onlyContinue.put("continue-on-error", true);
        Map<String, Object> document = pipelineOf(onlyContinue, Map.of());

        List<ActionDiagnostic> diagnostics = diagnose(document);
        assertEquals(List.of("ACT001", "ACT001"), codes(diagnostics));
        assertEquals(List.of("pipeline[0]", "pipeline[1]"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("缺少阶段类型"));
    }

    @Test
    void missingOrEmptyPipelineReportsAct007() {
        assertEquals(List.of("ACT007"), codes(diagnose(Map.of())));

        Map<String, Object> empty = map("pipeline", List.of());
        List<ActionDiagnostic> diagnostics = diagnose(empty);
        assertEquals(List.of("ACT007"), codes(diagnostics));
        assertEquals(List.of("pipeline"), paths(diagnostics));

        Map<String, Object> notAList = map("pipeline", "damage");
        assertEquals(List.of("ACT007"), codes(diagnose(notAList)));
    }

    @Test
    void childrenKeyWorksLikePipelineKey() {
        ActionLine line = compile(pipelineOf(
                map("repeat", map("times", 2, "children", List.of(map("damage", map("amount", 1)))))));
        ActionStage repeat = line.stages().get(0);
        assertEquals(1, repeat.children().size());
        assertEquals("damage", repeat.children().get(0).type());
        assertFalse(repeat.parameters().containsKey("children"));
        assertEquals(2, line.stageCount());
    }

    @Test
    void nonCompositeStageWithChildrenReportsAct012() {
        Map<String, Object> document = pipelineOf(
                map("damage", map("amount", 1, "pipeline", List.of(map("heal", map("amount", 1))))));
        List<ActionDiagnostic> diagnostics = diagnose(document);
        assertEquals(List.of("ACT012"), codes(diagnostics));
        assertEquals(List.of("pipeline[0]"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("damage"));
        assertTrue(diagnostics.get(0).message().contains("不接受子管线"));

        Map<String, Object> withChildren = pipelineOf(
                map("message", map("text", "hi", "children", List.of(map("heal", map("amount", 1))))));
        assertEquals(List.of("ACT012"), codes(diagnose(withChildren)));
    }

    // ── 参数诊断 ACT002 / ACT003 ──────────────────────────────────────────────

    @Test
    void missingRequiredParametersAreCollectedTogether() {
        Map<String, Object> document = pipelineOf(
                map("damage", Map.of()),
                map("potion", map("effect", "speed")),
                map("sound", Map.of()),
                map("command", Map.of()));

        List<ActionDiagnostic> diagnostics = diagnose(document);
        assertEquals(List.of("ACT002", "ACT002", "ACT002", "ACT002"), codes(diagnostics));
        assertEquals(List.of(
                "pipeline[0].damage.amount",
                "pipeline[1].potion.duration",
                "pipeline[2].sound.key",
                "pipeline[3].command.command"), paths(diagnostics));
        for (ActionDiagnostic diagnostic : diagnostics) {
            assertTrue(diagnostic.message().startsWith("缺少必填参数 `"), diagnostic.message());
        }
    }

    @Test
    void stageSpecificParameterValidation() {
        Map<String, Object> document = pipelineOf(
                map("damage", map("amount", -1)),
                map("heal", map("amount", -0.5)),
                map("knockback", map("strength", -2)),
                map("ray", map("range", -1)),
                map("area", map("radius", 0)),
                map("delay", map("duration", 0)));

        List<ActionDiagnostic> diagnostics = diagnose(document);
        assertEquals(List.of("ACT003", "ACT003", "ACT003", "ACT003", "ACT003", "ACT003"), codes(diagnostics));
        assertEquals(List.of(
                "pipeline[0].damage.amount",
                "pipeline[1].heal.amount",
                "pipeline[2].knockback.strength",
                "pipeline[3].ray.range",
                "pipeline[4].area.radius",
                "pipeline[5].delay.duration"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("不能为负数"));
        assertTrue(diagnostics.get(5).message().contains("延迟必须大于 0 tick"));
    }

    @Test
    void particleTitleAndActionbarAcceptAlternatives() {
        Map<String, Object> missing = pipelineOf(
                map("particle", Map.of()),
                map("title", Map.of()),
                map("actionbar", Map.of()));
        List<ActionDiagnostic> diagnostics = diagnose(missing);
        assertEquals(List.of("ACT002", "ACT002", "ACT002"), codes(diagnostics));
        assertEquals(List.of(
                "pipeline[0].particle.particle",
                "pipeline[1].title.title",
                "pipeline[2].actionbar.text"), paths(diagnostics));

        ActionLine line = compile(pipelineOf(
                map("particle", map("preset", "flame-ring")),
                map("title", map("key", "skill.title")),
                map("actionbar", map("key", "skill.actionbar"))));
        assertEquals(3, line.stageCount());
    }

    @Test
    void repeatDiagnostics() {
        // 缺子管线 → ACT007
        List<ActionDiagnostic> noChildren = diagnose(pipelineOf(map("repeat", map("times", 2))));
        assertEquals(List.of("ACT007"), codes(noChildren));
        assertEquals(List.of("pipeline[0].pipeline"), paths(noChildren));

        // times 越界（0 与 > maxLoops）
        List<ActionDiagnostic> zeroTimes = diagnose(pipelineOf(
                map("repeat", map("times", 0, "pipeline", List.of(map("damage", map("amount", 1)))))));
        assertEquals(List.of("ACT009"), codes(zeroTimes));
        assertEquals(List.of("pipeline[0].repeat.times"), paths(zeroTimes));

        List<ActionDiagnostic> tooMany = diagnose(pipelineOf(
                map("repeat", map("times", 21, "pipeline", List.of(map("damage", map("amount", 1)))))));
        assertEquals(List.of("ACT009"), codes(tooMany));
        assertTrue(tooMany.get(0).message().contains("1..20"));

        // times 缺省 → 必填 ACT002 + 范围 ACT009
        List<ActionDiagnostic> missingTimes = diagnose(pipelineOf(
                map("repeat", map("pipeline", List.of(map("damage", map("amount", 1)))))));
        assertEquals(List.of("ACT002", "ACT009"), codes(missingTimes));

        // interval 写坏 → parseTicks 报 ACT003，回退 0 不再报 ACT009
        List<ActionDiagnostic> badInterval = diagnose(pipelineOf(
                map("repeat", map("times", 2, "interval", "later",
                        "pipeline", List.of(map("damage", map("amount", 1)))))));
        assertEquals(List.of("ACT003"), codes(badInterval));
        assertEquals(List.of("pipeline[0].repeat.interval"), paths(badInterval));
    }

    @Test
    void probabilityDiagnostics() {
        List<ActionDiagnostic> chanceOutOfRange = diagnose(pipelineOf(
                map("probability", map("chance", 1.5, "pipeline", List.of(map("damage", map("amount", 1)))))));
        assertEquals(List.of("ACT010"), codes(chanceOutOfRange));
        assertEquals(List.of("pipeline[0].probability.chance"), paths(chanceOutOfRange));

        List<ActionDiagnostic> negativeChance = diagnose(pipelineOf(
                map("probability", map("chance", -0.1, "pipeline", List.of(map("damage", map("amount", 1)))))));
        assertEquals(List.of("ACT010"), codes(negativeChance));

        List<ActionDiagnostic> noChildren = diagnose(pipelineOf(map("probability", map("chance", 0.5))));
        assertEquals(List.of("ACT007"), codes(noChildren));
        assertEquals(List.of("pipeline[0].pipeline"), paths(noChildren));

        ActionLine ok = compile(pipelineOf(
                map("probability", map("chance", 0.35, "pipeline", List.of(map("message", map("text", "x")))))));
        assertEquals(1, ok.stages().get(0).children().size());
    }

    // ── 目标诊断 ACT006 / ACT011 ─────────────────────────────────────────────

    @Test
    void validTargetShapesAndDefaults() {
        for (String type : List.of("self", "nearby", "ray", "area", "party", "marker")) {
            Map<String, Object> document = pipelineOf(map("damage", map("amount", 1)));
            document.put("target", map("type", type));
            List<ActionDiagnostic> diagnostics = diagnose(document);
            assertTrue(diagnostics.isEmpty(), type + " → " + diagnostics);
            ActionTarget target = compile(document).target();
            assertEquals(type, target.type());
            assertEquals(8.0D, target.range());
            assertEquals(3.0D, target.radius());
            assertEquals(16, target.maxTargets());
            assertFalse(target.throughWall());
            assertEquals("self".equals(type), target.allowEmpty());
            assertEquals("caster", target.center());
        }

        Map<String, Object> stringTarget = pipelineOf(map("damage", map("amount", 1)));
        stringTarget.put("target", "NEARBY");
        ActionTarget parsed = compile(stringTarget).target();
        assertEquals("nearby", parsed.type());
        assertTrue(parsed.allowEmpty(), "字符串目标沿用默认 allow-empty=true");
        assertEquals(16, parsed.maxTargets());

        Map<String, Object> emptyTarget = pipelineOf(map("damage", map("amount", 1)));
        emptyTarget.put("target", Map.of());
        ActionTarget self = compile(emptyTarget).target();
        assertEquals("self", self.type());
        assertTrue(self.allowEmpty());
    }

    @Test
    void invalidTargetReportsAct006() {
        Map<String, Object> unknownType = pipelineOf(map("damage", map("amount", 1)));
        unknownType.put("target", map("type", "enemy"));
        List<ActionDiagnostic> diagnostics = diagnose(unknownType);
        assertEquals(List.of("ACT006"), codes(diagnostics));
        assertEquals(List.of("target.type"), paths(diagnostics));
        assertTrue(diagnostics.get(0).message().contains("enemy"));
        assertThrows(ActionException.class, () -> compile(unknownType), "未知目标类型不得通过编译");

        Map<String, Object> unknownString = pipelineOf(map("damage", map("amount", 1)));
        unknownString.put("target", "boss");
        assertEquals(List.of("ACT006"), codes(diagnose(unknownString)));

        Map<String, Object> wrongShape = pipelineOf(map("damage", map("amount", 1)));
        wrongShape.put("target", 42);
        List<ActionDiagnostic> shape = diagnose(wrongShape);
        assertEquals(List.of("ACT006"), codes(shape));
        assertEquals(List.of("target"), paths(shape));
        assertThrows(ActionException.class, () -> compile(wrongShape));
    }

    @Test
    void targetMaxTargetsAboveModuleLimitReportsAct011() {
        ActionCompilerSupport tight = new ActionCompilerSupport(CATALOG, new ActionLimits(64, 8, 4, 20));

        Map<String, Object> atLimit = pipelineOf(map("damage", map("amount", 1)));
        atLimit.put("target", map("type", "nearby", "max-targets", 4));
        assertTrue(tight.diagnose(skill(atLimit)).isEmpty());

        Map<String, Object> over = pipelineOf(map("damage", map("amount", 1)));
        over.put("target", map("type", "nearby", "max-targets", 5));
        List<ActionDiagnostic> diagnostics = tight.diagnose(skill(over));
        assertEquals(List.of("ACT011"), codes(diagnostics));
        assertEquals(List.of("target.max-targets"), paths(diagnostics));

        Map<String, Object> defaulted = pipelineOf(map("damage", map("amount", 1)));
        defaulted.put("target", map("type", "nearby"));
        assertEquals(4, tight.compile(skill(defaulted)).target().maxTargets(),
                "未写 max-targets 时取模块上限，不应触发 ACT011");
        assertTrue(tight.diagnose(skill(defaulted)).isEmpty());
    }

    // ── 上限 ACT004 / ACT005 与 ActionLimits ─────────────────────────────────

    @Test
    void nestingBeyondMaxDepthReportsAct004() {
        Map<String, Object> innermost = map("damage", map("amount", 1));
        Map<String, Object> level3 = map("repeat", map("times", 1, "pipeline", List.of(innermost)));
        Map<String, Object> level2 = map("repeat", map("times", 1, "pipeline", List.of(level3)));
        Map<String, Object> level1 = map("repeat", map("times", 1, "pipeline", List.of(level2)));

        ActionCompilerSupport depthTwo = new ActionCompilerSupport(CATALOG, new ActionLimits(64, 2, 16, 20));
        List<ActionDiagnostic> diagnostics = depthTwo.diagnose(skill(pipelineOf(level1)));
        // 深度 3 的 repeat 被拒后返回 null，导致深度 2 的 repeat 看起来没有子阶段而再报 ACT007
        assertEquals(List.of("ACT004", "ACT007"), codes(diagnostics));
        assertEquals("pipeline[0].pipeline[0].pipeline[0]", diagnostics.get(0).path());
        assertTrue(diagnostics.get(0).message().contains("嵌套深度 3 超过上限 2"));
        assertEquals("pipeline[0].pipeline[0].pipeline", diagnostics.get(1).path());

        // 深度 2 恰好合法：repeat(depth 1) → damage(depth 2)
        ActionCompilerSupport exact = new ActionCompilerSupport(CATALOG, new ActionLimits(64, 2, 16, 20));
        ActionLine ok = exact.compile(skill(pipelineOf(level3)));
        assertEquals(2, ok.stageCount());
        assertTrue(exact.diagnose(skill(pipelineOf(level3))).isEmpty());
    }

    @Test
    void stageCountBeyondMaxStagesReportsAct005AndCountsNested() {
        ActionCompilerSupport three = new ActionCompilerSupport(CATALOG, new ActionLimits(3, 8, 16, 20));

        List<ActionDiagnostic> flat = three.diagnose(skill(pipelineOf(
                map("damage", map("amount", 1)),
                map("damage", map("amount", 2)),
                map("damage", map("amount", 3)),
                map("damage", map("amount", 4)))));
        assertEquals(List.of("ACT005"), codes(flat));
        assertEquals(List.of("pipeline"), paths(flat));
        assertTrue(flat.get(0).message().contains("阶段总数 4 超过上限 3"));

        List<ActionDiagnostic> nested = three.diagnose(skill(pipelineOf(
                map("repeat", map("times", 2, "pipeline", List.of(
                        map("damage", map("amount", 1)),
                        map("heal", map("amount", 1)),
                        map("message", map("text", "x"))))))));
        assertEquals(List.of("ACT005"), codes(nested), "repeat 本身 + 3 个子阶段 = 4 > 3");

        ActionLine exact = three.compile(skill(pipelineOf(
                map("repeat", map("times", 2, "pipeline", List.of(
                        map("damage", map("amount", 1)),
                        map("heal", map("amount", 1))))))));
        assertEquals(3, exact.stageCount());
    }

    @Test
    void actionLimitsClampToConfiguredBounds() {
        assertEquals(new ActionLimits(64, 8, 16, 20), new ActionLimits(0, 0, 0, 0));
        assertEquals(new ActionLimits(64, 8, 16, 20), new ActionLimits(-3, -4, -5, -6));
        assertEquals(new ActionLimits(512, 32, 256, 200), new ActionLimits(9999, 9999, 9999, 9999));
        assertEquals(new ActionLimits(10, 3, 5, 7), new ActionLimits(10, 3, 5, 7));
        assertEquals(new ActionLimits(64, 8, 16, 20), ActionLimits.defaults());
    }

    // ── 写法兼容 ──────────────────────────────────────────────────────────────

    @Test
    void explicitTypeAndParamsFormIsAccepted() {
        Map<String, Object> stage = map("type", "DAMAGE", "params", map("amount", 2), "continue-on-error", true);
        ActionLine line = compile(pipelineOf(stage));
        ActionStage compiled = line.stages().get(0);
        assertEquals("damage", compiled.type());
        assertEquals(2.0D, compiled.number("amount", 0.0D));
        assertTrue(compiled.continueOnError());

        Map<String, Object> noParams = map("type", "delay");
        List<ActionDiagnostic> diagnostics = diagnose(pipelineOf(noParams));
        assertEquals(List.of("ACT002", "ACT003"), codes(diagnostics));
        assertEquals(List.of("pipeline[0].delay.duration", "pipeline[0].delay.duration"), paths(diagnostics));
    }

    @Test
    void stageKeysAreNormalisedToLowerCase() {
        ActionLine line = compile(pipelineOf(map("DAMAGE", map("amount", 1))));
        assertEquals("damage", line.stages().get(0).type());
    }

    @Test
    void continueOnErrorReadFromStageOrParamsAndRemovedFromParams() {
        Map<String, Object> fromParamsStage = map("message", map("text", "hi", "continue-on-error", "true"));
        ActionStage fromParams = compile(pipelineOf(fromParamsStage)).stages().get(0);
        assertTrue(fromParams.continueOnError(), "字符串 true 也应识别");
        assertFalse(fromParams.parameters().containsKey("continue-on-error"));

        Map<String, Object> stageLevel = new LinkedHashMap<>();
        stageLevel.put("continue-on-error", false);
        stageLevel.put("damage", map("amount", 1, "continue-on-error", true));
        ActionStage compiled = compile(pipelineOf(stageLevel)).stages().get(0);
        assertFalse(compiled.continueOnError(), "阶段层显式 false 优先于参数层");
        assertFalse(compiled.parameters().containsKey("continue-on-error"));

        ActionStage defaulted = compile(pipelineOf(map("damage", map("amount", 1)))).stages().get(0);
        assertFalse(defaulted.continueOnError());
    }

    // ── 行号回退与诊断格式 ────────────────────────────────────────────────────

    @Test
    void lineIndexResolvesMostSpecificDiagnosticLine() {
        Map<String, Object> document = pipelineOf(
                map("damage", Map.of()),
                map("fly", Map.of()),
                map("delay", map("duration", "later")));
        document.put("cost", map("cooldown", "bad"));
        Map<String, Integer> lineIndex = new LinkedHashMap<>();
        lineIndex.put("pipeline[0].damage", 12);
        lineIndex.put("pipeline[1]", 20);
        lineIndex.put("pipeline[2].delay.duration", 31);

        ActionDefinition definition = new ActionDefinition("demo/test-skill", "", "test.yml", document, lineIndex);
        List<ActionDiagnostic> diagnostics = COMPILER.diagnose(definition);

        assertEquals(List.of("ACT003", "ACT002", "ACT001", "ACT003", "ACT003"), codes(diagnostics));
        // cost.cooldown：索引里没有该路径及任何前缀 → 0
        assertEquals(0, diagnostics.get(0).line());
        // pipeline[0].damage.amount：精确路径未命中，回退到 pipeline[0].damage → 12
        assertEquals(12, diagnostics.get(1).line());
        // pipeline[1].fly：回退到 pipeline[1] → 20
        assertEquals(20, diagnostics.get(2).line());
        // pipeline[2].delay.duration：精确命中 → 31（解析失败与延迟<=0 两条都定位到同一行）
        assertEquals(31, diagnostics.get(3).line());
        assertEquals(31, diagnostics.get(4).line());
        assertEquals("pipeline[2].delay.duration", diagnostics.get(4).path());
    }

    @Test
    void diagnosticFormatIncludesPathLineAndSuggestion() {
        ActionDiagnostic full = new ActionDiagnostic(
                "ACT002", "pipeline[0].damage.amount", "缺少必填参数 `amount`", "补上 amount 后重新编译", 12);
        assertEquals("ACT002 @pipeline[0].damage.amount:12 缺少必填参数 `amount`；建议：补上 amount 后重新编译",
                full.format());

        ActionDiagnostic bare = new ActionDiagnostic("ACT001", "pipeline[0]", "未知阶段", "");
        assertEquals("ACT001 @pipeline[0] 未知阶段", bare.format());

        assertEquals(0, bare.line());
        assertTrue(bare.suggestion().isBlank());
    }

    // ── 阶段目录与自定义阶段 ──────────────────────────────────────────────────

    @Test
    void stageCatalogBuiltinsAreCaseInsensitiveAndComplete() {
        assertEquals(24, CATALOG.descriptors().size());
        assertTrue(CATALOG.supports("damage"));
        assertTrue(CATALOG.supports("DAMAGE"));
        assertTrue(CATALOG.supports("  Give-Item "));
        assertFalse(CATALOG.supports("fly"));
        assertFalse(CATALOG.supports(null));
        StageDescriptor damage = CATALOG.find("DAMAGE");
        assertNotNull(damage);
        assertEquals("damage", damage.type());
        assertEquals("main", damage.threadModel());
        assertEquals(Set.of("amount"), damage.requiredParameters());
        assertFalse(CATALOG.custom("damage"));
    }

    @Test
    void customStagesCanBeRegisteredUsedAndRemoved() {
        StageCatalog catalog = new StageCatalog();
        ActionCompilerSupport compiler = new ActionCompilerSupport(catalog, ActionLimits.defaults());
        StageDescriptor fly = new StageDescriptor("fly", "飞行", "main", Set.of("speed"));

        assertTrue(catalog.addCustom(fly));
        assertTrue(catalog.custom("FLY"));
        assertEquals(25, catalog.descriptors().size());
        assertEquals("飞行", catalog.find("fly").description());

        assertFalse(catalog.addCustom(new StageDescriptor("fly", "重复", "main", Set.of())));
        assertFalse(catalog.addCustom(new StageDescriptor("damage", "覆盖内置", "main", Set.of())));
        assertFalse(catalog.addCustom(null));
        assertFalse(catalog.addCustom(new StageDescriptor("  ", "空类型", "main", Set.of())));

        ActionDefinition valid = skill(pipelineOf(map("fly", map("speed", 3))));
        assertTrue(compiler.diagnose(valid).isEmpty(), "注册后新编译的技能立刻可用");

        List<ActionDiagnostic> missing = compiler.diagnose(skill(pipelineOf(map("fly", Map.of()))));
        assertEquals(List.of("ACT002"), codes(missing));
        assertEquals(List.of("pipeline[0].fly.speed"), paths(missing));

        assertTrue(catalog.removeCustom("fly"));
        assertFalse(catalog.removeCustom("fly"));
        assertFalse(catalog.removeCustom(null));
        assertFalse(catalog.supports("fly"));
        assertEquals(List.of("ACT001"), codes(compiler.diagnose(valid)), "移除后重新编译报未知阶段");
        assertTrue(catalog.customDescriptors().isEmpty());
    }

    // ── ActionStage 参数读取 ──────────────────────────────────────────────────

    @Test
    void actionStageParameterAccessorsCoerceSafely() {
        ActionStage stage = new ActionStage("demo", map(
                "text", "hi",
                "amount", "3.5",
                "count", 4,
                "flag", "true",
                "broken", "abc"), List.of(), false);

        assertEquals("hi", stage.string("text", "fallback"));
        assertEquals("fallback", stage.string("missing", "fallback"));
        assertEquals(3.5D, stage.number("amount", 0.0D));
        assertEquals(4.0D, stage.number("count", 0.0D));
        assertEquals(1.5D, stage.number("broken", 1.5D), "非数字字符串回退默认值");
        assertEquals(3.5D, stage.number("missing", 3.5D));
        assertEquals(4, stage.integer("count", 0));
        assertEquals(4, stage.integer("amount", 0), "3.5 四舍五入为 4");
        assertTrue(stage.bool("flag", false));
        assertTrue(stage.bool("missing", true));
        assertFalse(stage.bool("text", false));
        assertThrows(UnsupportedOperationException.class, () -> stage.parameters().put("x", 1));
        assertEquals("demo", stage.type());
        assertEquals("", new ActionStage(null, null, null, false).type());
        assertTrue(new ActionStage("x", null, null, false).children().isEmpty());
    }
}
