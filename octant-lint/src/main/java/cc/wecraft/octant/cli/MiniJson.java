package cc.wecraft.octant.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 离线校验用的极小严格 JSON 解析器。
 *
 * <p>只接受标准 JSON：对象、数组、字符串、数字、true/false/null；拒绝重复键、
 * 尾随内容与过深嵌套。用于检查资源包 {@code pack.mcmeta}、物品定义与模型 JSON，
 * 不进入服务端内核，也不替代通用 JSON 库。</p>
 */
final class MiniJson {

    private static final int MAX_DEPTH = 64;

    private final String text;
    private int index;

    private MiniJson(String text) {
        this.text = text;
    }

    static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON 文本为空");
        }
        MiniJson parser = new MiniJson(text);
        parser.skipWhitespace();
        Object value = parser.readValue(0);
        parser.skipWhitespace();
        if (parser.index != text.length()) {
            throw parser.error("JSON 末尾存在多余内容");
        }
        return value;
    }

    private Object readValue(int depth) {
        if (depth > MAX_DEPTH) {
            throw error("JSON 嵌套过深（上限 " + MAX_DEPTH + " 层）");
        }
        skipWhitespace();
        if (index >= text.length()) {
            throw error("JSON 意外结束");
        }
        char ch = text.charAt(index);
        return switch (ch) {
            case '{' -> readObject(depth + 1);
            case '[' -> readArray(depth + 1);
            case '"' -> readString();
            case 't' -> readLiteral("true", Boolean.TRUE);
            case 'f' -> readLiteral("false", Boolean.FALSE);
            case 'n' -> readLiteral("null", null);
            default -> readNumber();
        };
    }

    private Map<String, Object> readObject(int depth) {
        expect('{');
        Map<String, Object> map = new LinkedHashMap<>();
        skipWhitespace();
        if (peek('}')) {
            index++;
            return map;
        }
        while (true) {
            skipWhitespace();
            if (!peek('"')) {
                throw error("JSON 对象键必须是字符串");
            }
            String key = readString();
            skipWhitespace();
            expect(':');
            Object value = readValue(depth);
            if (map.containsKey(key)) {
                throw error("JSON 对象键重复：" + key);
            }
            map.put(key, value);
            skipWhitespace();
            if (peek(',')) {
                index++;
                continue;
            }
            if (peek('}')) {
                index++;
                return map;
            }
            throw error("JSON 对象缺少逗号或右花括号");
        }
    }

    private List<Object> readArray(int depth) {
        expect('[');
        List<Object> list = new ArrayList<>();
        skipWhitespace();
        if (peek(']')) {
            index++;
            return list;
        }
        while (true) {
            list.add(readValue(depth));
            skipWhitespace();
            if (peek(',')) {
                index++;
                continue;
            }
            if (peek(']')) {
                index++;
                return list;
            }
            throw error("JSON 数组缺少逗号或右方括号");
        }
    }

    private String readString() {
        expect('"');
        StringBuilder out = new StringBuilder();
        while (index < text.length()) {
            char ch = text.charAt(index++);
            if (ch == '"') {
                return out.toString();
            }
            if (ch == '\\') {
                if (index >= text.length()) {
                    throw error("JSON 字符串转义不完整");
                }
                char escaped = text.charAt(index++);
                switch (escaped) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> out.append(readUnicode());
                    default -> throw error("JSON 字符串包含非法转义：\\" + escaped);
                }
            } else if (ch < 0x20) {
                throw error("JSON 字符串包含未转义控制字符");
            } else {
                out.append(ch);
            }
        }
        throw error("JSON 字符串未闭合");
    }

    private char readUnicode() {
        if (index + 4 > text.length()) {
            throw error("JSON Unicode 转义不完整");
        }
        String hex = text.substring(index, index + 4);
        index += 4;
        try {
            return (char) Integer.parseInt(hex, 16);
        } catch (NumberFormatException error) {
            throw error("JSON Unicode 转义非法：" + hex);
        }
    }

    private Object readLiteral(String literal, Object value) {
        if (!text.startsWith(literal, index)) {
            throw error("JSON 字面量非法");
        }
        index += literal.length();
        return value;
    }

    private Object readNumber() {
        int start = index;
        if (peek('-')) {
            index++;
        }
        if (index >= text.length() || !Character.isDigit(text.charAt(index))) {
            throw error("JSON 数字非法");
        }
        if (text.charAt(index) == '0') {
            index++;
        } else {
            while (index < text.length() && Character.isDigit(text.charAt(index))) {
                index++;
            }
        }
        boolean decimal = false;
        if (peek('.')) {
            decimal = true;
            index++;
            if (index >= text.length() || !Character.isDigit(text.charAt(index))) {
                throw error("JSON 小数部分非法");
            }
            while (index < text.length() && Character.isDigit(text.charAt(index))) {
                index++;
            }
        }
        if (peek('e') || peek('E')) {
            decimal = true;
            index++;
            if (peek('+') || peek('-')) {
                index++;
            }
            if (index >= text.length() || !Character.isDigit(text.charAt(index))) {
                throw error("JSON 指数部分非法");
            }
            while (index < text.length() && Character.isDigit(text.charAt(index))) {
                index++;
            }
        }
        String raw = text.substring(start, index);
        try {
            if (!decimal) {
                long value = Long.parseLong(raw);
                if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
                    return (int) value;
                }
                return value;
            }
            double value = Double.parseDouble(raw);
            if (!Double.isFinite(value)) {
                throw error("JSON 数字超出范围：" + raw);
            }
            return value;
        } catch (NumberFormatException error) {
            throw error("JSON 数字非法：" + raw);
        }
    }

    private void skipWhitespace() {
        while (index < text.length()) {
            char ch = text.charAt(index);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                index++;
            } else {
                return;
            }
        }
    }

    private boolean peek(char expected) {
        return index < text.length() && text.charAt(index) == expected;
    }

    private void expect(char expected) {
        if (!peek(expected)) {
            throw error("JSON 期望 `" + expected + "`");
        }
        index++;
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message + "（位置 " + index + "）");
    }
}
