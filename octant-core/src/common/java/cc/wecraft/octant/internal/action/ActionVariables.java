package cc.wecraft.octant.internal.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单次动作执行的局部变量作用域。
 *
 * <p>初始值来自 {@link cc.wecraft.octant.api.action.ActionContext#variables()}
 * 的不可变快照，写回只发生在当前执行实例的副本中：同一执行的后续阶段、分支、
 * 重复迭代与延迟续接共享这份作用域；不同执行之间互不可见，也不会修改调用方
 * 传入的上下文或占位符。</p>
 *
 * <p>文本占位符导出只包含标量值（字符串/数值/布尔），数值若为整数值去掉
 * {@code .0} 后缀，避免 {@code {combo}} 渲染成 {@code 3.0}。</p>
 */
final class ActionVariables {

    private final Map<String, Object> values;

    ActionVariables(Map<String, Object> initial) {
        this.values = new LinkedHashMap<>();
        if (initial != null) {
            for (Map.Entry<String, Object> entry : initial.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    values.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    /** 当前作用域的不可变快照，供表达式求值读取。 */
    Map<String, Object> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** 写入一个标量变量值（覆盖同名初始值或先前写回值）。 */
    void set(String name, Object value) {
        if (name == null || name.isBlank() || value == null) {
            throw new IllegalArgumentException("variable name/value must not be null");
        }
        values.put(name, value);
    }

    /** 导出标量变量为文本占位符字符串。 */
    Map<String, String> placeholders() {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String formatted = format(entry.getValue());
            if (formatted != null) {
                result.put(entry.getKey(), formatted);
            }
        }
        return result;
    }

    /** 给执行轨迹用的短值展示。 */
    static String format(Object value) {
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Boolean bool) {
            return bool.toString();
        }
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (!Double.isFinite(raw)) {
                return null;
            }
            if (raw == Math.rint(raw) && Math.abs(raw) <= 9.0E15D) {
                return Long.toString((long) raw);
            }
            return Double.toString(raw);
        }
        return null;
    }
}
