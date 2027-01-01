package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.CompiledExpression;
import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;
import cc.wecraft.octant.api.script.ExpressionValue;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.LongSupplier;

/**
 * 默认表达式引擎实现：纯计算、线程安全、带 LRU 编译缓存。
 *
 * <p>不触碰 Bukkit 或文件系统，因此可以在离线单测与 compile 阶段直接使用。
 * 缓存键为归一化后的源文本；缓存容量 0 表示关闭缓存。求值期间不持有缓存锁，
 * 每份 {@link CompiledExpression} 都被多次求值共享，但步数/超时状态每次新建。</p>
 */
public final class SimpleExpressionEngine implements ExpressionEngine {

    private final ExpressionLimits limits;
    private final Set<String> variables;
    private final Set<String> functions;
    private final LongSupplier clock;
    private final Map<String, CompiledExpression> cache;

    public SimpleExpressionEngine(ExpressionLimits limits, Set<String> variables) {
        this(limits, variables, System::nanoTime);
    }

    /**
     * @param clock 计时源，默认 {@link System#nanoTime()}；单测可注入以确定性触发超时
     */
    public SimpleExpressionEngine(ExpressionLimits limits, Set<String> variables, LongSupplier clock) {
        this.limits = Objects.requireNonNull(limits, "limits");
        TreeSet<String> sorted = new TreeSet<>(variables == null ? Set.of() : variables);
        this.variables = Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
        this.functions = ScriptFunctions.names();
        this.clock = clock == null ? System::nanoTime : clock;
        this.cache = new LinkedHashMap<>(16, 0.75F, true);
    }

    @Override
    public CompiledExpression compile(String source) {
        String normalized = source == null ? "" : source.trim();
        if (normalized.isEmpty()) {
            throw new ExpressionException("SCRIPT_SYNTAX", 0, "表达式不能为空");
        }
        if (normalized.length() > limits.maxLength()) {
            throw new ExpressionException("SCRIPT_LENGTH_LIMIT", limits.maxLength(),
                    "表达式长度 " + normalized.length() + " 超过上限 " + limits.maxLength());
        }
        if (limits.cacheSize() > 0) {
            synchronized (cache) {
                CompiledExpression cached = cache.get(normalized);
                if (cached != null) {
                    return cached;
                }
            }
        }
        ScriptNode root = parse(normalized);
        CompiledExpression compiled = new Compiled(normalized, root, limits, clock);
        if (limits.cacheSize() > 0) {
            synchronized (cache) {
                cache.put(normalized, compiled);
                while (cache.size() > limits.cacheSize()) {
                    Iterator<String> eldest = cache.keySet().iterator();
                    eldest.next();
                    eldest.remove();
                }
            }
        }
        return compiled;
    }

    @Override
    public Set<String> variables() {
        return variables;
    }

    @Override
    public Set<String> functions() {
        return functions;
    }

    @Override
    public ExpressionLimits limits() {
        return limits;
    }

    private ScriptNode parse(String normalized) {
        ScriptLexer lexer = new ScriptLexer(normalized, limits.maxLength());
        List<ScriptLexer.Token> tokens = lexer.tokenize();
        return new ScriptParser(tokens, variables, limits).parse();
    }

    private static final class Compiled implements CompiledExpression {

        private final String source;
        private final ScriptNode root;
        private final ExpressionLimits limits;
        private final LongSupplier clock;

        private Compiled(String source, ScriptNode root, ExpressionLimits limits, LongSupplier clock) {
            this.source = source;
            this.root = root;
            this.limits = limits;
            this.clock = clock;
        }

        @Override
        public String source() {
            return source;
        }

        @Override
        public ExpressionValue evaluate(ExpressionContext context) {
            EvalState state = new EvalState(context, limits, clock);
            Object result = root.eval(state);
            if (result instanceof Double number) {
                return ExpressionValue.number(number);
            }
            if (result instanceof Boolean bool) {
                return ExpressionValue.bool(bool);
            }
            if (result instanceof String text) {
                return ExpressionValue.string(text);
            }
            throw new ExpressionException("SCRIPT_TYPE", root.position(),
                    "表达式结果不能是" + ScriptFunctions.typeName(result) + "（列表只能用于 contains(...)）");
        }
    }
}
