package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.script.ExpressionException;
import cc.wecraft.octant.api.script.ExpressionLimits;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 递归下降解析器：把 token 流编成不可变 AST。
 *
 * <p>编译期校验：语法、括号/一元/函数嵌套深度、函数名与参数个数、变量白名单。
 * 优先级从低到高：{@code ||} → {@code &&} → 一元 {@code !} → 比较 →
 * {@code + -} → {@code * / %} → 一元 {@code + -} → 基本项（字面量/变量/函数/括号）。</p>
 */
final class ScriptParser {

    private final List<ScriptLexer.Token> tokens;
    private final Set<String> whitelist;
    private final ExpressionLimits limits;
    private int current;
    private int depth;

    ScriptParser(List<ScriptLexer.Token> tokens, Set<String> whitelist, ExpressionLimits limits) {
        this.tokens = tokens;
        this.whitelist = whitelist == null ? Set.of() : whitelist;
        this.limits = limits;
    }

    ScriptNode parse() {
        if (check(ScriptLexer.Type.EOF)) {
            throw syntax(peek().position(), "表达式不能为空");
        }
        ScriptNode node = parseOr();
        if (!check(ScriptLexer.Type.EOF)) {
            throw syntax(peek().position(), "多余的内容 '" + peek().text() + "'");
        }
        return node;
    }

    private ScriptNode parseOr() {
        ScriptNode left = parseAnd();
        while (match(ScriptLexer.Type.OR)) {
            int pos = previous().position();
            ScriptNode right = parseAnd();
            left = new ScriptNodes.Binary("||", left, right, pos);
        }
        return left;
    }

    private ScriptNode parseAnd() {
        ScriptNode left = parseNot();
        while (match(ScriptLexer.Type.AND)) {
            int pos = previous().position();
            ScriptNode right = parseNot();
            left = new ScriptNodes.Binary("&&", left, right, pos);
        }
        return left;
    }

    private ScriptNode parseNot() {
        if (check(ScriptLexer.Type.NOT) || check(ScriptLexer.Type.BANG)) {
            int pos = peek().position();
            advance();
            enter(pos);
            ScriptNode operand = parseNot();
            exit();
            return new ScriptNodes.Unary("!", operand, pos);
        }
        return parseComparison();
    }

    private ScriptNode parseComparison() {
        ScriptNode left = parseAdditive();
        if (isComparison(peek().type())) {
            ScriptLexer.Token operator = advance();
            ScriptNode right = parseAdditive();
            if (isComparison(peek().type())) {
                throw syntax(peek().position(), "比较运算不能连写，请用 && 组合多个条件");
            }
            return new ScriptNodes.Binary(operator.text(), left, right, operator.position());
        }
        return left;
    }

    private ScriptNode parseAdditive() {
        ScriptNode left = parseMultiplicative();
        while (check(ScriptLexer.Type.PLUS) || check(ScriptLexer.Type.MINUS)) {
            ScriptLexer.Token operator = advance();
            ScriptNode right = parseMultiplicative();
            left = new ScriptNodes.Binary(operator.text(), left, right, operator.position());
        }
        return left;
    }

    private ScriptNode parseMultiplicative() {
        ScriptNode left = parseUnary();
        while (check(ScriptLexer.Type.STAR) || check(ScriptLexer.Type.SLASH) || check(ScriptLexer.Type.PERCENT)) {
            ScriptLexer.Token operator = advance();
            ScriptNode right = parseUnary();
            left = new ScriptNodes.Binary(operator.text(), left, right, operator.position());
        }
        return left;
    }

    private ScriptNode parseUnary() {
        if (check(ScriptLexer.Type.MINUS) || check(ScriptLexer.Type.PLUS)) {
            ScriptLexer.Token operator = advance();
            enter(operator.position());
            ScriptNode operand = parseUnary();
            exit();
            return new ScriptNodes.Unary(operator.text(), operand, operator.position());
        }
        return parsePrimary();
    }

    private ScriptNode parsePrimary() {
        ScriptLexer.Token token = peek();
        switch (token.type()) {
            case NUMBER -> {
                advance();
                return new ScriptNodes.Literal(token.number(), token.position());
            }
            case STRING -> {
                advance();
                return new ScriptNodes.Literal(token.text(), token.position());
            }
            case TRUE, FALSE -> {
                advance();
                return new ScriptNodes.Literal(token.type() == ScriptLexer.Type.TRUE, token.position());
            }
            case IDENT -> {
                advance();
                if (check(ScriptLexer.Type.LPAREN)) {
                    return parseCall(token);
                }
                return variable(token);
            }
            case LPAREN -> {
                int pos = token.position();
                advance();
                enter(pos);
                ScriptNode inner = parseOr();
                expect(ScriptLexer.Type.RPAREN, pos, "缺少右括号 )");
                exit();
                return inner;
            }
            case EOF -> throw syntax(token.position(), "表达式不完整");
            default -> throw syntax(token.position(), "意外的符号 '" + token.text() + "'");
        }
    }

    private ScriptNode parseCall(ScriptLexer.Token nameToken) {
        String name = nameToken.text();
        int pos = nameToken.position();
        ScriptFunctions.Spec spec = ScriptFunctions.find(name);
        if (spec == null) {
            throw new ExpressionException("SCRIPT_UNKNOWN_FUNCTION", pos,
                    "未知函数 " + name + "（可用：" + String.join(", ", ScriptFunctions.names()) + "）");
        }
        advance();
        enter(pos);
        List<ScriptNode> arguments = new ArrayList<>();
        if (!check(ScriptLexer.Type.RPAREN)) {
            do {
                arguments.add(parseOr());
            } while (match(ScriptLexer.Type.COMMA));
        }
        expect(ScriptLexer.Type.RPAREN, pos, "函数 " + name + " 缺少右括号 )");
        exit();
        if (!spec.accepts(arguments.size())) {
            throw new ExpressionException("SCRIPT_ARITY", pos,
                    "函数 " + name + " 需要 " + spec.arityText() + " 个参数，实际 " + arguments.size() + " 个");
        }
        return new ScriptNodes.Call(name, arguments.toArray(new ScriptNode[0]), pos);
    }

    private ScriptNode variable(ScriptLexer.Token token) {
        String name = token.text();
        if (!whitelist.contains(name)) {
            throw new ExpressionException("SCRIPT_UNKNOWN_VARIABLE", token.position(), unknownVariableMessage(name));
        }
        return new ScriptNodes.Variable(name, token.position());
    }

    private String unknownVariableMessage(String name) {
        StringBuilder message = new StringBuilder("未知变量 `").append(name).append("`");
        if (ScriptFunctions.isFunction(name)) {
            message.append("；").append(name).append(" 是函数，请写成 ").append(name).append("(...)");
        } else if (whitelist.isEmpty()) {
            message.append("；当前白名单为空（检查 modules/script.yml 的 variables.whitelist）");
        } else {
            List<String> preview = whitelist.stream().sorted().limit(8).toList();
            message.append("；可用变量：").append(String.join(", ", preview));
            if (whitelist.size() > preview.size()) {
                message.append(" 等 ").append(whitelist.size()).append(" 个");
            }
        }
        return message.toString();
    }

    private void enter(int pos) {
        if (++depth > limits.maxDepth()) {
            throw new ExpressionException("SCRIPT_DEPTH_LIMIT", pos,
                    "表达式嵌套深度超过上限 " + limits.maxDepth());
        }
    }

    private void exit() {
        depth--;
    }

    private static boolean isComparison(ScriptLexer.Type type) {
        return switch (type) {
            case EQ, NE, LT, LE, GT, GE -> true;
            default -> false;
        };
    }

    private ScriptLexer.Token peek() {
        return tokens.get(current);
    }

    private ScriptLexer.Token previous() {
        return tokens.get(current - 1);
    }

    private boolean check(ScriptLexer.Type type) {
        return tokens.get(current).type() == type;
    }

    private boolean match(ScriptLexer.Type type) {
        if (check(type)) {
            current++;
            return true;
        }
        return false;
    }

    private ScriptLexer.Token advance() {
        return tokens.get(current++);
    }

    private void expect(ScriptLexer.Type type, int startPos, String message) {
        if (match(type)) {
            return;
        }
        ScriptLexer.Token found = peek();
        String where = found.type() == ScriptLexer.Type.EOF ? "表达式结尾" : "'" + found.text() + "'";
        throw syntax(found.position(), message + "（起始位置 " + startPos + "，实际遇到 " + where + "）");
    }

    private static ExpressionException syntax(int pos, String message) {
        return new ExpressionException("SCRIPT_SYNTAX", pos, message);
    }
}
