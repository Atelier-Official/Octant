package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.ExpressionException;

import java.util.List;

/**
 * AST 节点实现。所有节点不可变，求值只读写本次 {@link EvalState}。
 *
 * <p>语义要点：逻辑与/或短路；算术只接受数值且除零、非有限结果报错；
 * 比较要求两侧同类型（大小比较只接受数值）；列表只能传给 {@code contains}。</p>
 */
final class ScriptNodes {

    private ScriptNodes() {
    }

    record Literal(Object value, int position) implements ScriptNode {

        @Override
        public Object eval(EvalState state) {
            state.step(position);
            return value;
        }
    }

    record Variable(String name, int position) implements ScriptNode {

        @Override
        public Object eval(EvalState state) {
            state.step(position);
            return state.variable(name, position);
        }
    }

    record Unary(String operator, ScriptNode operand, int position) implements ScriptNode {

        @Override
        public Object eval(EvalState state) {
            state.step(position);
            Object value = operand.eval(state);
            return switch (operator) {
                case "!" -> !bool(value, "运算符 !", position);
                case "-" -> -number(value, "一元 -", position);
                case "+" -> number(value, "一元 +", position);
                default -> throw new IllegalStateException("unknown unary operator: " + operator);
            };
        }
    }

    record Binary(String operator, ScriptNode left, ScriptNode right, int position) implements ScriptNode {

        @Override
        public Object eval(EvalState state) {
            state.step(position);
            if ("&&".equals(operator)) {
                boolean leftValue = bool(left.eval(state), "运算符 &&", position);
                if (!leftValue) {
                    return Boolean.FALSE;
                }
                return bool(right.eval(state), "运算符 &&", position);
            }
            if ("||".equals(operator)) {
                boolean leftValue = bool(left.eval(state), "运算符 ||", position);
                if (leftValue) {
                    return Boolean.TRUE;
                }
                return bool(right.eval(state), "运算符 ||", position);
            }
            Object l = left.eval(state);
            Object r = right.eval(state);
            return switch (operator) {
                case "+", "-", "*", "/", "%" -> arithmetic(operator, l, r, position);
                case "==" -> equal(l, r, position);
                case "!=" -> !equal(l, r, position);
                case "<", "<=", ">", ">=" -> compare(operator, l, r, position);
                default -> throw new IllegalStateException("unknown binary operator: " + operator);
            };
        }

        private static Double arithmetic(String operator, Object left, Object right, int position) {
            double a = number(left, "运算符 " + operator, position);
            double b = number(right, "运算符 " + operator, position);
            double result;
            switch (operator) {
                case "+" -> result = a + b;
                case "-" -> result = a - b;
                case "*" -> result = a * b;
                case "/" -> {
                    if (b == 0.0D) {
                        throw new ExpressionException("SCRIPT_DIVIDE_BY_ZERO", position, "除数不能为 0");
                    }
                    result = a / b;
                }
                case "%" -> {
                    if (b == 0.0D) {
                        throw new ExpressionException("SCRIPT_DIVIDE_BY_ZERO", position, "取余的除数不能为 0");
                    }
                    result = a % b;
                }
                default -> throw new IllegalStateException("unknown arithmetic operator: " + operator);
            }
            if (!Double.isFinite(result)) {
                throw new ExpressionException("SCRIPT_NUMBER_RANGE", position,
                        "运算结果超出数值范围：" + a + " " + operator + " " + b);
            }
            return result;
        }

        private static boolean equal(Object left, Object right, int position) {
            if (left instanceof Double a && right instanceof Double b) {
                return Double.compare(a, b) == 0;
            }
            if (left instanceof Boolean a && right instanceof Boolean b) {
                return a.equals(b);
            }
            if (left instanceof String a && right instanceof String b) {
                return a.equals(b);
            }
            throw new ExpressionException("SCRIPT_TYPE", position,
                    "运算符 ==/!= 不能比较 " + typeName(left) + " 与 " + typeName(right));
        }

        private static boolean compare(String operator, Object left, Object right, int position) {
            double a = number(left, "运算符 " + operator, position);
            double b = number(right, "运算符 " + operator, position);
            return switch (operator) {
                case "<" -> a < b;
                case "<=" -> a <= b;
                case ">" -> a > b;
                case ">=" -> a >= b;
                default -> throw new IllegalStateException("unknown comparison operator: " + operator);
            };
        }
    }

    record Call(String function, ScriptNode[] arguments, int position) implements ScriptNode {

        @Override
        public Object eval(EvalState state) {
            state.step(position);
            Object[] values = new Object[arguments.length];
            for (int i = 0; i < arguments.length; i++) {
                values[i] = arguments[i].eval(state);
            }
            ScriptFunctions.Spec spec = ScriptFunctions.find(function);
            if (spec == null) {
                throw new ExpressionException("SCRIPT_UNKNOWN_FUNCTION", position,
                        "未知函数 " + function + "（可用：" + String.join(", ", ScriptFunctions.names()) + "）");
            }
            Object result = spec.implementation().apply(List.of(values), function, position);
            if (result instanceof Double number && !Double.isFinite(number)) {
                throw new ExpressionException("SCRIPT_NUMBER_RANGE", position,
                        "函数 " + function + " 的结果超出数值范围");
            }
            return result;
        }
    }

    static double number(Object value, String where, int position) {
        if (value instanceof Double number) {
            return number;
        }
        throw new ExpressionException("SCRIPT_TYPE", position,
                where + " 需要数值，实际为 " + typeName(value));
    }

    static boolean bool(Object value, String where, int position) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new ExpressionException("SCRIPT_TYPE", position,
                where + " 需要布尔值，实际为 " + typeName(value));
    }

    static String typeName(Object value) {
        return ScriptFunctions.typeName(value);
    }
}
