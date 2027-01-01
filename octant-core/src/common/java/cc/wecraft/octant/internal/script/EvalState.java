package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.ExpressionContext;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;

import java.util.function.LongSupplier;

/**
 * 单次求值的运行状态：变量上下文、步数与超时计时。
 *
 * <p>每次 {@code evaluate} 新建一个实例，不跨线程共享；所有节点访问都先调用
 * {@link #step(int)} 计步，超过 {@code maxSteps} 或超过 {@code timeoutMillis}
 * 立即抛错，保证任何合法编译产物都在有限预算内结束。</p>
 */
final class EvalState {

    private final ExpressionContext context;
    private final ExpressionLimits limits;
    private final LongSupplier clock;
    private final long startNanos;
    private final long timeoutNanos;
    private int steps;

    EvalState(ExpressionContext context, ExpressionLimits limits, LongSupplier clock) {
        this.context = context == null ? ExpressionContext.empty() : context;
        this.limits = limits;
        this.clock = clock == null ? System::nanoTime : clock;
        this.startNanos = this.clock.getAsLong();
        this.timeoutNanos = limits.timeoutMillis() * 1_000_000L;
    }

    void step(int position) {
        steps++;
        if (steps > limits.maxSteps()) {
            throw new ExpressionException("SCRIPT_STEP_LIMIT", position,
                    "求值步数超过上限 " + limits.maxSteps());
        }
        if (clock.getAsLong() - startNanos > timeoutNanos) {
            throw new ExpressionException("SCRIPT_TIMEOUT", position,
                    "求值超时（超过 " + limits.timeoutMillis() + "ms）");
        }
    }

    Object variable(String name, int position) {
        if (!context.contains(name)) {
            throw new ExpressionException("SCRIPT_MISSING_VARIABLE", position,
                    "变量 `" + name + "` 未提供");
        }
        return context.get(name);
    }
}
