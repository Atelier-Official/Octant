package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.CompiledExpression;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.api.script.ExpressionValue;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 表达式引擎单测：语法/优先级/短路/函数/白名单/类型错误/限额（长度、深度、
 * 步数、确定性超时）/LRU 缓存/上下文归一化/并发求值。
 */
class SimpleExpressionEngineTest {

    private static final ExpressionLimits LIMITS = ExpressionLimits.defaults();
    private static final Set<String> VARS = Set.of(
            "health", "health_percent", "level", "sneaking", "on_ground",
            "target_exists", "target_tags", "trigger", "missing_ok", "combo");

    private static SimpleExpressionEngine engine() {
        return new SimpleExpressionEngine(LIMITS, VARS);
    }

    private static double number(String source) {
        return engine().evaluate(source, ExpressionContext.empty()).asNumber();
    }

    private static boolean bool(String source) {
        return engine().test(source, ExpressionContext.empty());
    }

    private static ExpressionException error(String source) {
        return assertThrows(ExpressionException.class, () -> engine().compile(source).evaluate(ExpressionContext.empty()));
    }

    private static ExpressionException compileError(String source) {
        return assertThrows(ExpressionException.class, () -> engine().compile(source));
    }

    private static void assertCode(String expected, ExpressionException error) {
        assertEquals(expected, error.code(), error.format());
    }

    // ── 算术与优先级 ──────────────────────────────────────────────────────────

    @Test
    void arithmeticPrecedenceAndParentheses() {
        assertEquals(7.0D, number("1 + 2 * 3"));
        assertEquals(9.0D, number("(1 + 2) * 3"));
        assertEquals(-3.0D, number("-5 + +2"));
        assertEquals(3.5D, number("7 / 2"));
        assertEquals(1.0D, number("7 % 3"));
        assertEquals(3.0D, number("- - 3"));
        assertEquals(14.0D, number("2 * (3 + 4)"));
        assertEquals(5.0D, number("10 - 6 / 2 - 2"));
    }

    @Test
    void comparisonsAndEquality() {
        assertTrue(bool("2 < 3 && 3 <= 3 && 4 > 3 && 4 >= 4"));
        assertTrue(bool("1 == 1.0"));
        assertTrue(bool("'a' == \"a\""));
        assertTrue(bool("true != false"));
        assertTrue(bool("'a' != 'b'"));
        assertTrue(engine().test("health >= 10", ExpressionContext.of("health", 12.5D)));
        assertFalse(engine().test("health >= 10", ExpressionContext.of("health", 9.5D)));
    }

    @Test
    void booleanLogicKeywordsAndShortCircuit() {
        assertTrue(bool("true || false && false"));
        assertTrue(bool("!false && not (1 > 2)"));
        assertTrue(bool("false or true and true"));
        // 短路：右侧引用未提供的白名单变量也不会报 MISSING_VARIABLE。
        assertFalse(bool("false && health > 9"));
        assertTrue(bool("true || health > 9"));
        assertFalse(bool("false and health > 9"));
        assertTrue(bool("true or health > 9"));
    }

    // ── 函数 ──────────────────────────────────────────────────────────────────

    @Test
    void builtInFunctions() {
        assertEquals(1.0D, number("min(3, 1, 2)"));
        assertEquals(5.0D, number("max(1, 5, 2)"));
        assertEquals(2.5D, number("abs(-2.5)"));
        assertEquals(2.0D, number("round(2.4)"));
        assertEquals(3.0D, number("round(2.5)"));
        assertEquals(2.0D, number("floor(2.9)"));
        assertEquals(3.0D, number("ceil(2.1)"));
        assertEquals(10.0D, number("clamp(12, 0, 10)"));
        assertEquals(0.0D, number("clamp(-1, 0, 10)"));
        assertEquals(5.0D, number("clamp(5, 0, 10)"));
        assertEquals(4.0D, number("min(max(2, 5), 4)"));
        assertTrue(bool("contains('abcdef', 'cde')"));
        assertFalse(bool("contains('abc', 'z')"));
        assertTrue(engine().test("contains(target_tags, 'boss')",
                ExpressionContext.of("target_tags", List.of("boss", "elite"))));
        assertFalse(engine().test("contains(target_tags, 'boss')",
                ExpressionContext.of("target_tags", List.of("elite"))));
        assertTrue(engine().test("contains(target_tags, 2)",
                ExpressionContext.of("target_tags", List.of(1, 2, 3))));
        assertEquals(8.0D, number("min(9, 8, 10, 11, 12, 13, 14, 15)"));
    }

    @Test
    void functionErrors() {
        assertCode("SCRIPT_UNKNOWN_FUNCTION", compileError("foo(1)"));
        assertCode("SCRIPT_ARITY", compileError("min(1)"));
        assertCode("SCRIPT_ARITY", compileError("abs(1, 2)"));
        assertCode("SCRIPT_ARITY", compileError("clamp(1, 2)"));
        assertCode("SCRIPT_ARITY", compileError("min()"));
        assertCode("SCRIPT_ARGUMENT", error("clamp(5, 10, 1)"));
        assertCode("SCRIPT_TYPE", error("abs('x')"));
        assertCode("SCRIPT_TYPE", error("min(1, true)"));
        assertCode("SCRIPT_TYPE", error("contains(1, 1)"));
        assertCode("SCRIPT_TYPE", error("contains('abc', 1)"));
    }

    // ── 变量与白名单 ──────────────────────────────────────────────────────────

    @Test
    void variablesWhitelistAndRuntimeLookup() {
        SimpleExpressionEngine engine = engine();
        assertTrue(engine.test("health_percent < 0.5 && trigger == 'right-click'",
                ExpressionContext.builder()
                        .put("health_percent", 0.25D)
                        .put("trigger", "right-click")
                        .build()));
        ExpressionException unknown = compileError("secret > 0");
        assertCode("SCRIPT_UNKNOWN_VARIABLE", unknown);
        assertTrue(unknown.getMessage().contains("未知变量"), unknown.getMessage());
        assertTrue(unknown.position() > 0);
        ExpressionException functionHint = compileError("min > 0");
        assertCode("SCRIPT_UNKNOWN_VARIABLE", functionHint);
        assertTrue(functionHint.getMessage().contains("是函数"), functionHint.getMessage());
        assertCode("SCRIPT_MISSING_VARIABLE", error("missing_ok > 0"));
        ExpressionContext listContext = ExpressionContext.of("target_tags", List.of("boss"));
        ExpressionException listResult = assertThrows(ExpressionException.class,
                () -> engine().evaluate("target_tags", listContext));
        assertCode("SCRIPT_TYPE", listResult);
        assertCode("SCRIPT_MISSING_VARIABLE", error("contains(target_tags, 'x')"));
        assertEquals(17, new SimpleExpressionEngine(LIMITS, Set.copyOf(ScriptSettings.DEFAULT_WHITELIST)).variables().size());
    }

    @Test
    void whitelistIsImmutableAndSorted() {
        SimpleExpressionEngine engine = new SimpleExpressionEngine(LIMITS, Set.of("zeta", "alpha"));
        assertEquals(List.of("alpha", "zeta"), new ArrayList<>(engine.variables()));
        assertThrows(UnsupportedOperationException.class, () -> engine.variables().add("x"));
        assertTrue(engine.functions().contains("clamp"));
        assertEquals(LIMITS, engine.limits());
    }

    // ── 上下文归一化 ──────────────────────────────────────────────────────────

    @Test
    void contextNormalizationAndImmutability() {
        ExpressionContext context = ExpressionContext.builder()
                .put("count", 3)
                .put("ratio", 0.5F)
                .put("char", 'x')
                .put("text", new StringBuilder("hi"))
                .put("flag", true)
                .put("tags", List.of("a", "b"))
                .put("removed", "value")
                .put("removed", null)
                .build();
        assertEquals(3.0D, context.get("count"));
        assertEquals(0.5D, context.get("ratio"));
        assertEquals(Double.class, context.get("ratio").getClass());
        assertEquals("x", context.get("char"));
        assertEquals("hi", context.get("text"));
        assertEquals(true, context.get("flag"));
        assertEquals(List.of("a", "b"), context.get("tags"));
        assertFalse(context.contains("removed"));
        assertThrows(UnsupportedOperationException.class, () -> context.variables().put("x", 1));

        ExpressionContext copy = context.toBuilder().put("extra", 1).build();
        assertTrue(copy.contains("extra"));
        assertFalse(context.contains("extra"));

        assertEquals(ExpressionContext.empty(), ExpressionContext.of(Map.of()));
        assertEquals("v", ExpressionContext.of("name", "v").get("name"));
        ExpressionContext built = ExpressionContext.of(Map.of("a", 1, "b", "two"));
        assertTrue(built.contains("a") && built.contains("b"));
    }

    @Test
    void contextRejectsInvalidNamesAndValues() {
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("1bad", 1));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("has space", 1));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("", 1));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("map", Map.of("a", 1)));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("obj", new Object()));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("nan", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("inf", Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("nested", List.of(List.of(1))));
        assertThrows(IllegalArgumentException.class, () -> ExpressionContext.builder().put("badList", List.of(Double.NaN)));
    }

    // ── 语法错误 ──────────────────────────────────────────────────────────────

    @Test
    void syntaxErrors() {
        assertCode("SCRIPT_SYNTAX", compileError(""));
        assertCode("SCRIPT_SYNTAX", compileError("   "));
        assertCode("SCRIPT_SYNTAX", compileError("1 +"));
        assertCode("SCRIPT_SYNTAX", compileError("1 & 2"));
        assertCode("SCRIPT_SYNTAX", compileError("1 | 2"));
        assertCode("SCRIPT_SYNTAX", compileError("a = 1"));
        assertCode("SCRIPT_SYNTAX", compileError("1 < 2 < 3"));
        assertCode("SCRIPT_SYNTAX", compileError("min(1, 2"));
        assertCode("SCRIPT_SYNTAX", compileError("'abc"));
        assertCode("SCRIPT_SYNTAX", compileError("1..2"));
        assertCode("SCRIPT_SYNTAX", compileError("(1 + 2"));
        assertCode("SCRIPT_SYNTAX", compileError("1 + )"));
        assertCode("SCRIPT_SYNTAX", compileError("1 2"));
        assertCode("SCRIPT_SYNTAX", compileError("contains('a\\q', 'a')"));
        assertCode("SCRIPT_SYNTAX", compileError("'line1\nline2'"));
        assertCode("SCRIPT_SYNTAX", compileError("1."));
        ExpressionException trailing = compileError("1 + 2)");
        assertTrue(trailing.position() > 0);
        assertTrue(trailing.getMessage().contains("多余"), trailing.getMessage());
    }

    // ── 限额 ──────────────────────────────────────────────────────────────────

    @Test
    void lengthLimitRejectsOversizedSource() {
        SimpleExpressionEngine engine = new SimpleExpressionEngine(
                new ExpressionLimits(32, 128, 16, 5, 16), VARS);
        String source = "1 + ".repeat(12) + "1";
        ExpressionException error = assertThrows(ExpressionException.class, () -> engine.compile(source));
        assertCode("SCRIPT_LENGTH_LIMIT", error);
        assertEquals(3.0D, engine.evaluate("1 + 1 + 1", ExpressionContext.empty()).asNumber());
    }

    @Test
    void depthLimitCountsParensFunctionsAndUnary() {
        SimpleExpressionEngine strict = new SimpleExpressionEngine(
                new ExpressionLimits(512, 128, 4, 5, 16), VARS);
        assertEquals(1.0D, strict.evaluate("((((1))))", ExpressionContext.empty()).asNumber());
        assertCode("SCRIPT_DEPTH_LIMIT",
                assertThrows(ExpressionException.class, () -> strict.compile("(((((1)))))")));
        assertCode("SCRIPT_DEPTH_LIMIT",
                assertThrows(ExpressionException.class, () -> strict.compile("!!!!!true")));
        assertEquals(Boolean.TRUE, strict.evaluate("!!!!true", ExpressionContext.empty()).asBoolean());
        assertCode("SCRIPT_DEPTH_LIMIT",
                assertThrows(ExpressionException.class, () -> strict.compile("abs(abs(abs(abs(abs(1)))))")));
        assertEquals(1.0D, strict.evaluate("abs(abs(abs(abs(1))))", ExpressionContext.empty()).asNumber());
    }

    @Test
    void stepLimitCountsAstNodesAndRespectsBoundary() {
        SimpleExpressionEngine strict = new SimpleExpressionEngine(
                new ExpressionLimits(512, 5, 16, 5, 16), VARS);
        // 3 个节点（+ 与两个字面量）刚好等于上限 5 以内。
        assertEquals(2.0D, strict.evaluate("1 + 1", ExpressionContext.empty()).asNumber());
        // 9 个节点：4 个二元 + 5 个字面量。
        assertCode("SCRIPT_STEP_LIMIT",
                assertThrows(ExpressionException.class, () -> strict.evaluate("1 + 1 + 1 + 1 + 1", ExpressionContext.empty())));
        SimpleExpressionEngine exact = new SimpleExpressionEngine(
                new ExpressionLimits(512, 3, 16, 5, 16), VARS);
        assertEquals(2.0D, exact.evaluate("1 + 1", ExpressionContext.empty()).asNumber());
        assertCode("SCRIPT_STEP_LIMIT",
                assertThrows(ExpressionException.class, () -> exact.evaluate("1 + 1 + 1", ExpressionContext.empty())));
    }

    @Test
    void timeoutIsMeasuredPerEvaluationWithInjectedClock() {
        AtomicLong tick = new AtomicLong();
        // 构造计时 0；之后每次计步推进 0.5ms，1ms 超时会在第 3 步触发。
        SimpleExpressionEngine engine = new SimpleExpressionEngine(
                new ExpressionLimits(512, 128, 16, 1, 16),
                VARS,
                () -> tick.getAndAdd(500_000L));
        CompiledExpression compiled = engine.compile("1 + 1");
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> compiled.evaluate(ExpressionContext.empty()));
        assertCode("SCRIPT_TIMEOUT", error);

        // 超时预算每次求值独立：换一个充裕上限的引擎同一表达式正常完成。
        SimpleExpressionEngine patient = new SimpleExpressionEngine(
                new ExpressionLimits(512, 128, 16, 1000, 16), VARS);
        assertEquals(2.0D, patient.evaluate("1 + 1", ExpressionContext.empty()).asNumber());
    }

    @Test
    void stepLimitTakesPrecedenceOverTimeout() {
        AtomicLong tick = new AtomicLong();
        SimpleExpressionEngine engine = new SimpleExpressionEngine(
                new ExpressionLimits(512, 1, 16, 1000, 16),
                VARS,
                () -> tick.getAndAdd(1_000_000L));
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> engine.evaluate("1 + 1", ExpressionContext.empty()));
        assertCode("SCRIPT_STEP_LIMIT", error);
    }

    // ── 类型错误、除零与范围 ──────────────────────────────────────────────────

    @Test
    void typeErrors() {
        assertCode("SCRIPT_TYPE", error("1 + true"));
        assertCode("SCRIPT_TYPE", error("'a' + 1"));
        assertCode("SCRIPT_TYPE", error("1 < 'a'"));
        assertCode("SCRIPT_TYPE", error("1 == 'a'"));
        assertCode("SCRIPT_TYPE", error("true && 1"));
        assertCode("SCRIPT_TYPE", error("!1"));
        assertCode("SCRIPT_TYPE", error("-true"));
        assertCode("SCRIPT_TYPE", error("1 && 2"));
        ExpressionException listEquality = assertThrows(ExpressionException.class,
                () -> engine().evaluate("target_tags == target_tags", ExpressionContext.of("target_tags", List.of())));
        assertCode("SCRIPT_TYPE", listEquality);
    }

    @Test
    void divideByZeroAndNumberRange() {
        assertCode("SCRIPT_DIVIDE_BY_ZERO", error("1 / 0"));
        assertCode("SCRIPT_DIVIDE_BY_ZERO", error("1 % 0"));
        assertCode("SCRIPT_DIVIDE_BY_ZERO", error("1 / (2 - 2)"));
        assertCode("SCRIPT_NUMBER_RANGE", compileError("9".repeat(400)));
        SimpleExpressionEngine wide = new SimpleExpressionEngine(
                new ExpressionLimits(2048, 512, 16, 50, 16), VARS);
        String huge = "9".repeat(300);
        ExpressionException overflow = assertThrows(ExpressionException.class,
                () -> wide.evaluate(huge + " * " + huge, ExpressionContext.empty()));
        assertCode("SCRIPT_NUMBER_RANGE", overflow);
    }

    @Test
    void stringEscapesAndQuotes() {
        assertTrue(bool("'it\\'s' == \"it's\""));
        assertTrue(bool("'\\n' == \"\\n\""));
        assertTrue(bool("'a\\\\b' == \"a\\\\b\""));
        assertTrue(bool("'tab\\there' == \"tab\\there\""));
        assertEquals("a\nb", engine().evaluate("'a\\nb'", ExpressionContext.empty()).asString());
    }

    // ── 求值结果与 test 口径 ──────────────────────────────────────────────────

    @Test
    void valueKindsAndStrictBooleanTest() {
        SimpleExpressionEngine engine = engine();
        ExpressionValue number = engine.evaluate("1 + 2", ExpressionContext.empty());
        assertTrue(number.isNumber());
        assertEquals(ExpressionValue.Kind.NUMBER, number.kind());
        assertEquals(3.0D, number.asNumber());
        assertEquals(3.0D, number.raw());
        assertThrows(IllegalStateException.class, number::asBoolean);

        ExpressionValue flag = engine.evaluate("true && !false", ExpressionContext.empty());
        assertTrue(flag.isBoolean());
        assertEquals(true, flag.raw());
        assertEquals(ExpressionValue.bool(true), flag);
        assertEquals(ExpressionValue.bool(true).hashCode(), flag.hashCode());

        ExpressionValue text = engine.evaluate("'ab'", ExpressionContext.empty());
        assertEquals(ExpressionValue.Kind.STRING, text.kind());
        assertEquals("ab", text.asString());
        assertEquals("ab", text.raw());
        assertThrows(IllegalStateException.class, text::asNumber);

        assertThrows(ExpressionException.class, () -> engine.test("1 + 1", ExpressionContext.empty()));
        ExpressionException nonBoolean = assertThrows(ExpressionException.class,
                () -> engine.test("'x'", ExpressionContext.empty()));
        assertCode("SCRIPT_TYPE", nonBoolean);
        assertTrue(nonBoolean.getMessage().contains("布尔值"), nonBoolean.getMessage());

        assertThrows(IllegalArgumentException.class, () -> ExpressionValue.number(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> ExpressionValue.number(Double.POSITIVE_INFINITY));
        assertEquals(ExpressionValue.number(2.0D), ExpressionValue.number(2.0D));
        assertFalse(ExpressionValue.number(2.0D).equals(ExpressionValue.bool(true)));
        assertTrue(ExpressionValue.string("s").toString().contains("STRING"));
    }

    // ── 编译缓存与并发 ────────────────────────────────────────────────────────

    @Test
    void compileCacheReturnsSameInstanceAndEvictsLeastRecentlyUsed() {
        SimpleExpressionEngine cached = new SimpleExpressionEngine(
                new ExpressionLimits(512, 128, 16, 5, 2), VARS);
        CompiledExpression first = cached.compile("1 + 1");
        assertSame(first, cached.compile(" 1 + 1 "), "归一化后相同的源文本命中缓存");
        assertEquals("1 + 1", first.source());
        CompiledExpression second = cached.compile("2 + 2");
        assertSame(first, cached.compile("1 + 1"), "再次访问刷新 LRU，second 成为最久未用");
        CompiledExpression third = cached.compile("3 + 3");
        // 容量 2：插入 3+3 时淘汰最久未用的 2+2，刚访问过的 1+1 保留。
        assertSame(first, cached.compile("1 + 1"));
        assertSame(third, cached.compile("3 + 3"));
        assertNotSame(second, cached.compile("2 + 2"), "被淘汰后重新编译得到新实例");

        SimpleExpressionEngine uncached = new SimpleExpressionEngine(
                new ExpressionLimits(512, 128, 16, 5, 0), VARS);
        assertNotSame(uncached.compile("1 + 1"), uncached.compile("1 + 1"));
    }

    @Test
    void concurrentEvaluationsAreIsolatedAndThreadSafe() throws Exception {
        // 本用例验证共享引擎与缓存的并发隔离，不验证超时边界；默认 5ms 墙钟预算在共享 CI 上会因调度抖动误报，
        // 超时语义由带注入时钟的 timeoutIsMeasuredPerEvaluationWithInjectedClock 确定性覆盖。
        SimpleExpressionEngine shared = new SimpleExpressionEngine(
                new ExpressionLimits(512, 128, 16, 1000, 256), VARS);
        String source = "min(health, 20) * 2 + level";
        int threads = 8;
        int iterations = 150;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int base = t;
            futures.add(pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        double health = 5 + base;
                        int level = i % 10;
                        double expected = Math.min(health, 20) * 2 + level;
                        double actual = shared.evaluate(source,
                                ExpressionContext.builder().put("health", health).put("level", level).build()).asNumber();
                        if (actual != expected) {
                            throw new AssertionError("expected " + expected + " but got " + actual);
                        }
                    }
                } catch (Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                }
            }));
        }
        start.countDown();
        for (java.util.concurrent.Future<?> future : futures) {
            future.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        if (failure.get() != null) {
            throw new AssertionError("并发求值失败", failure.get());
        }
    }

    @Test
    void limitsValidateRanges() {
        assertEquals(new ExpressionLimits(512, 128, 16, 5, 256), ExpressionLimits.defaults());
        assertThrows(IllegalArgumentException.class, () -> new ExpressionLimits(0, 1, 1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpressionLimits(1, 0, 1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpressionLimits(1, 1, 0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpressionLimits(1, 1, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpressionLimits(1, 1, 1, 1, -1));
        Map<String, Object> unused = new LinkedHashMap<>();
        assertTrue(unused.isEmpty());
        assertCode("SCRIPT_TYPE", error("'ab' + 'cd'"));
    }
}
