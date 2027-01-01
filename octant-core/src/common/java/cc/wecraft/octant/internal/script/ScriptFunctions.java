package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.ExpressionException;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 内置函数表。
 *
 * <p>函数集合固定且封闭：{@code min(2..8)}、{@code max(2..8)}、{@code abs(1)}、
 * {@code round(1)}、{@code floor(1)}、{@code ceil(1)}、{@code clamp(3)}、
 * {@code contains(2)}。参数个数在编译期校验，实参类型在求值期校验。</p>
 */
final class ScriptFunctions {

    @FunctionalInterface
    interface Implementation {
        Object apply(List<Object> args, String name, int position);
    }

    record Spec(String name, int minArgs, int maxArgs, Implementation implementation) {

        boolean accepts(int arity) {
            return arity >= minArgs && arity <= maxArgs;
        }

        String arityText() {
            if (minArgs == maxArgs) {
                return String.valueOf(minArgs);
            }
            return minArgs + ".." + maxArgs;
        }
    }

    private static final Map<String, Spec> SPECS = new LinkedHashMap<>();

    static {
        register(new Spec("min", 2, 8, (args, name, pos) -> {
            double result = number(args, 0, name, pos);
            for (int i = 1; i < args.size(); i++) {
                result = Math.min(result, number(args, i, name, pos));
            }
            return result;
        }));
        register(new Spec("max", 2, 8, (args, name, pos) -> {
            double result = number(args, 0, name, pos);
            for (int i = 1; i < args.size(); i++) {
                result = Math.max(result, number(args, i, name, pos));
            }
            return result;
        }));
        register(new Spec("abs", 1, 1, (args, name, pos) -> Math.abs(number(args, 0, name, pos))));
        register(new Spec("round", 1, 1, (args, name, pos) -> (double) Math.round(number(args, 0, name, pos))));
        register(new Spec("floor", 1, 1, (args, name, pos) -> Math.floor(number(args, 0, name, pos))));
        register(new Spec("ceil", 1, 1, (args, name, pos) -> Math.ceil(number(args, 0, name, pos))));
        register(new Spec("clamp", 3, 3, (args, name, pos) -> {
            double value = number(args, 0, name, pos);
            double low = number(args, 1, name, pos);
            double high = number(args, 2, name, pos);
            if (low > high) {
                throw new ExpressionException("SCRIPT_ARGUMENT", pos,
                        "函数 clamp 的下限 " + low + " 不能大于上限 " + high);
            }
            return Math.min(Math.max(value, low), high);
        }));
        register(new Spec("contains", 2, 2, (args, name, pos) -> {
            Object container = args.get(0);
            Object needle = args.get(1);
            if (container instanceof String text) {
                if (!(needle instanceof String part)) {
                    throw new ExpressionException("SCRIPT_TYPE", pos,
                            "函数 contains 在字符串中查找时，第二个参数必须是字符串，实际为 " + typeName(needle));
                }
                return text.contains(part);
            }
            if (container instanceof List<?> list) {
                for (Object element : list) {
                    if (sameScalar(element, needle)) {
                        return true;
                    }
                }
                return false;
            }
            throw new ExpressionException("SCRIPT_TYPE", pos,
                    "函数 contains 的第一个参数必须是字符串或列表，实际为 " + typeName(container));
        }));
    }

    private ScriptFunctions() {
    }

    private static void register(Spec spec) {
        SPECS.put(spec.name(), spec);
    }

    static Spec find(String name) {
        return SPECS.get(name);
    }

    static boolean isFunction(String name) {
        return SPECS.containsKey(name);
    }

    static Set<String> names() {
        return Collections.unmodifiableSet(new TreeSet<>(SPECS.keySet()));
    }

    private static double number(List<Object> args, int index, String name, int pos) {
        Object value = args.get(index);
        if (value instanceof Double number) {
            return number;
        }
        throw new ExpressionException("SCRIPT_TYPE", pos,
                "函数 " + name + " 的第 " + (index + 1) + " 个参数必须是数值，实际为 " + typeName(value));
    }

    private static boolean sameScalar(Object left, Object right) {
        if (left instanceof Double leftNumber && right instanceof Double rightNumber) {
            return Double.compare(leftNumber, rightNumber) == 0;
        }
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.equals(rightText);
        }
        if (left instanceof Boolean leftBool && right instanceof Boolean rightBool) {
            return leftBool.equals(rightBool);
        }
        return false;
    }

    static String typeName(Object value) {
        if (value instanceof Double) {
            return "数值";
        }
        if (value instanceof Boolean) {
            return "布尔值";
        }
        if (value instanceof String) {
            return "字符串";
        }
        if (value instanceof List<?>) {
            return "列表";
        }
        return value == null ? "空值" : value.getClass().getSimpleName();
    }
}
