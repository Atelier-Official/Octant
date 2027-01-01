package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.ExpressionException;

import java.util.ArrayList;
import java.util.List;

/**
 * 表达式词法分析器：把源文本切成 token 流。
 *
 * <p>只识别受支持的子集；任何不认识的字符或运算符立即报 {@code SCRIPT_SYNTAX}，
 * 不会跳过或猜测。token 位置为 1 起的字符下标（相对归一化后的源文本）。</p>
 */
final class ScriptLexer {

    enum Type {
        NUMBER, STRING, IDENT, TRUE, FALSE, AND, OR, NOT,
        LPAREN, RPAREN, COMMA,
        PLUS, MINUS, STAR, SLASH, PERCENT,
        EQ, NE, LT, LE, GT, GE, BANG, EOF
    }

    record Token(Type type, String text, double number, int position) {
    }

    private final String source;
    private int index;

    ScriptLexer(String source, int maxLength) {
        String text = source == null ? "" : source;
        if (text.length() > maxLength) {
            throw new ExpressionException("SCRIPT_LENGTH_LIMIT", maxLength,
                    "表达式长度 " + text.length() + " 超过上限 " + maxLength);
        }
        this.source = text;
    }

    List<Token> tokenize() {
        List<Token> tokens = new ArrayList<>();
        int length = source.length();
        while (index < length) {
            char c = source.charAt(index);
            if (Character.isWhitespace(c)) {
                index++;
                continue;
            }
            int pos = index + 1;
            switch (c) {
                case '(' -> add(tokens, Type.LPAREN, "(", pos, 0, 1);
                case ')' -> add(tokens, Type.RPAREN, ")", pos, 0, 1);
                case ',' -> add(tokens, Type.COMMA, ",", pos, 0, 1);
                case '+' -> add(tokens, Type.PLUS, "+", pos, 0, 1);
                case '-' -> add(tokens, Type.MINUS, "-", pos, 0, 1);
                case '*' -> add(tokens, Type.STAR, "*", pos, 0, 1);
                case '/' -> add(tokens, Type.SLASH, "/", pos, 0, 1);
                case '%' -> add(tokens, Type.PERCENT, "%", pos, 0, 1);
                case '&' -> {
                    if (peekNext() == '&') {
                        add(tokens, Type.AND, "&&", pos, 0, 2);
                    } else {
                        throw syntax(pos, "单个 & 不支持，逻辑与请写 && 或 and");
                    }
                }
                case '|' -> {
                    if (peekNext() == '|') {
                        add(tokens, Type.OR, "||", pos, 0, 2);
                    } else {
                        throw syntax(pos, "单个 | 不支持，逻辑或请写 || 或 or");
                    }
                }
                case '=' -> {
                    if (peekNext() == '=') {
                        add(tokens, Type.EQ, "==", pos, 0, 2);
                    } else {
                        throw syntax(pos, "相等比较请写 ==（表达式不支持赋值）");
                    }
                }
                case '!' -> {
                    if (peekNext() == '=') {
                        add(tokens, Type.NE, "!=", pos, 0, 2);
                    } else {
                        add(tokens, Type.BANG, "!", pos, 0, 1);
                    }
                }
                case '<' -> {
                    if (peekNext() == '=') {
                        add(tokens, Type.LE, "<=", pos, 0, 2);
                    } else {
                        add(tokens, Type.LT, "<", pos, 0, 1);
                    }
                }
                case '>' -> {
                    if (peekNext() == '=') {
                        add(tokens, Type.GE, ">=", pos, 0, 2);
                    } else {
                        add(tokens, Type.GT, ">", pos, 0, 1);
                    }
                }
                case '\'', '"' -> tokens.add(readString(pos, c));
                default -> {
                    if (c >= '0' && c <= '9') {
                        tokens.add(readNumber(pos));
                    } else if (isIdentStart(c)) {
                        tokens.add(readIdentifier(pos));
                    } else {
                        throw syntax(pos, "无法识别的字符 '" + c + "'");
                    }
                }
            }
        }
        tokens.add(new Token(Type.EOF, "", 0, length + 1));
        return tokens;
    }

    private char peekNext() {
        return index + 1 < source.length() ? source.charAt(index + 1) : '\0';
    }

    private void add(List<Token> tokens, Type type, String text, int pos, double number, int width) {
        tokens.add(new Token(type, text, number, pos));
        index += width;
    }

    private Token readNumber(int pos) {
        int start = index;
        int length = source.length();
        while (index < length && isDigit(source.charAt(index))) {
            index++;
        }
        if (index < length && source.charAt(index) == '.') {
            int dot = index + 1;
            if (dot >= length || !isDigit(source.charAt(dot))) {
                throw syntax(dot + 1, "小数点后缺少数字");
            }
            index++;
            while (index < length && isDigit(source.charAt(index))) {
                index++;
            }
        }
        if (index < length && isIdentStart(source.charAt(index))) {
            throw syntax(index + 1, "数字后不能紧跟标识符，请检查是否漏写运算符");
        }
        String text = source.substring(start, index);
        double value;
        try {
            value = Double.parseDouble(text);
        } catch (NumberFormatException error) {
            throw new ExpressionException("SCRIPT_NUMBER_RANGE", pos, "数字超出范围：" + text);
        }
        if (!Double.isFinite(value)) {
            throw new ExpressionException("SCRIPT_NUMBER_RANGE", pos, "数字超出范围：" + text);
        }
        return new Token(Type.NUMBER, text, value, pos);
    }

    private Token readIdentifier(int pos) {
        int start = index;
        int length = source.length();
        while (index < length && isIdentPart(source.charAt(index))) {
            index++;
        }
        String text = source.substring(start, index);
        Type type = switch (text) {
            case "true" -> Type.TRUE;
            case "false" -> Type.FALSE;
            case "and" -> Type.AND;
            case "or" -> Type.OR;
            case "not" -> Type.NOT;
            default -> Type.IDENT;
        };
        return new Token(type, text, 0, pos);
    }

    private Token readString(int pos, char quote) {
        int length = source.length();
        index++;
        StringBuilder out = new StringBuilder();
        while (index < length) {
            char c = source.charAt(index);
            if (c == quote) {
                index++;
                return new Token(Type.STRING, out.toString(), 0, pos);
            }
            if (c == '\n' || c == '\r') {
                throw syntax(index + 1, "字符串未闭合（不允许裸换行）");
            }
            if (c == '\\') {
                if (index + 1 >= length) {
                    throw syntax(index + 1, "字符串转义不完整");
                }
                char escaped = source.charAt(index + 1);
                switch (escaped) {
                    case '\\' -> out.append('\\');
                    case '\'' -> out.append('\'');
                    case '"' -> out.append('"');
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    default -> throw syntax(index + 2, "不支持的转义序列 \\" + escaped);
                }
                index += 2;
                continue;
            }
            out.append(c);
            index++;
        }
        throw syntax(pos, "字符串未闭合");
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || isDigit(c);
    }

    private static ExpressionException syntax(int pos, String message) {
        return new ExpressionException("SCRIPT_SYNTAX", pos, message);
    }
}
