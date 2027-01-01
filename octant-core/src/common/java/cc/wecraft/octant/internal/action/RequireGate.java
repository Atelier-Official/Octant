package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import cc.wecraft.octant.api.action.ActionStage;
import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionValue;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;

/**
 * 运行期脚本阶段（{@code require}/{@code condition}/{@code set-var}）的求值钩子。
 *
 * <p>实现负责从释放者、目标、上下文与当前执行作用域构造变量表并求值表达式。
 * 表达式求值错误（缺变量、类型不符、超限、只读变量写入等）以
 * {@link RuntimeException} 抛出，由执行器按阶段失败处理（尊重
 * {@code continue-on-error}）。</p>
 */
public interface RequireGate {

    /**
     * 兼容旧调用方的 {@code require} 求值入口：不携带运行期局部变量。
     *
     * @return {@code null} 表示条件成立；否则返回阻断原因（失败提示文案）
     * @throws RuntimeException 表达式求值失败
     */
    String failureReason(
            ActionStage stage,
            ActionContext context,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider);

    /**
     * 携带当前执行作用域变量的 {@code require} 求值入口。
     *
     * <p>默认实现丢弃 {@code runtimeVariables} 并委托旧入口，保持旧替身测试兼容；
     * 真实实现（{@link ScriptRequireGate}）会先把运行期变量合并进表达式上下文。</p>
     *
     * @return {@code null} 表示条件成立；否则返回阻断原因（失败提示文案）
     * @throws RuntimeException 表达式求值失败
     */
    default String failureReason(
            ActionStage stage,
            ActionContext context,
            Map<String, Object> runtimeVariables,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        return failureReason(stage, context, caster, targets, provider);
    }

    /**
     * 求值任意表达式，返回数值/布尔/字符串结果。
     *
     * @throws RuntimeException 表达式求值失败；默认实现表示 script 未接入
     */
    default ExpressionValue evaluate(
            String expression,
            ActionContext context,
            Map<String, Object> runtimeVariables,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        throw new IllegalStateException("script 模块未启用，无法求值表达式");
    }

    /**
     * 以“必须是布尔值”的口径求值条件表达式。
     *
     * @throws ExpressionException 求值失败，或结果不是布尔值（{@code SCRIPT_TYPE}）
     */
    default boolean test(
            String expression,
            ActionContext context,
            Map<String, Object> runtimeVariables,
            Player caster,
            List<LivingEntity> targets,
            ActionEnergyProvider provider) {
        ExpressionValue value = evaluate(expression, context, runtimeVariables, caster, targets, provider);
        if (!value.isBoolean()) {
            throw new ExpressionException("SCRIPT_TYPE", 0,
                    "条件表达式必须返回布尔值，实际为 " + value.kind()
                            + "（可写成比较式，例如 " + expression.trim() + " > 0）");
        }
        return value.asBoolean();
    }

    /**
     * 目标变量是否允许被 {@code set-var} 写入；默认实现一律拒绝。
     */
    default boolean writable(String name) {
        return false;
    }
}
