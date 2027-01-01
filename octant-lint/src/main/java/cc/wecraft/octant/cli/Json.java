package cc.wecraft.octant.cli;

import java.util.Map;
import java.util.List;

/**
 * 极简 JSON 序列化工具：只覆盖 lint / simulate 输出需要的类型，
 * 避免为 CLI 引入额外 JSON 依赖。
 */
public final class Json {

    private Json() {
    }

    public static String stringify(Object value) {
        StringBuilder out = new StringBuilder(256);
        write(out, value, 0);
        return out.toString();
    }

    private static void write(StringBuilder out, Object value, int indent) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            out.append('"').append(escape(text)).append('"');
        } else if (value instanceof Boolean bool) {
            out.append(bool);
        } else if (value instanceof Number number) {
            out.append(number(number));
        } else if (value instanceof Map<?, ?> map) {
            writeMap(out, map, indent);
        } else if (value instanceof Iterable<?> iterable) {
            writeArray(out, iterable, indent);
        } else if (value instanceof Object[] array) {
            writeArray(out, List.of(array), indent);
        } else {
            out.append('"').append(escape(String.valueOf(value))).append('"');
        }
    }

    private static void writeMap(StringBuilder out, Map<?, ?> map, int indent) {
        if (map.isEmpty()) {
            out.append("{}");
            return;
        }
        out.append("{\n");
        int index = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            pad(out, indent + 1);
            out.append('"').append(escape(String.valueOf(entry.getKey()))).append("\": ");
            write(out, entry.getValue(), indent + 1);
            if (++index < map.size()) {
                out.append(',');
            }
            out.append('\n');
        }
        pad(out, indent);
        out.append('}');
    }

    private static void writeArray(StringBuilder out, Iterable<?> iterable, int indent) {
        List<Object> items = new java.util.ArrayList<>();
        for (Object item : iterable) {
            items.add(item);
        }
        if (items.isEmpty()) {
            out.append("[]");
            return;
        }
        out.append("[\n");
        for (int index = 0; index < items.size(); index++) {
            pad(out, indent + 1);
            write(out, items.get(index), indent + 1);
            if (index + 1 < items.size()) {
                out.append(',');
            }
            out.append('\n');
        }
        pad(out, indent);
        out.append(']');
    }

    private static void pad(StringBuilder out, int level) {
        out.append("  ".repeat(Math.max(0, level)));
    }

    private static String number(Number number) {
        if (number instanceof Double || number instanceof Float) {
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                return "null";
            }
            double rounded = Math.rint(value * 1_000_000.0D) / 1_000_000.0D;
            if (rounded == Math.rint(rounded) && Math.abs(rounded) < 1.0e15D) {
                return Long.toString((long) rounded);
            }
            return Double.toString(rounded);
        }
        return number.toString();
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 8);
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append(String.format("\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        return out.toString();
    }
}
