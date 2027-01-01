package cc.wecraft.octant.api.script;

import java.util.Objects;

/**
 * 表达式求值结果：数值、布尔值或字符串。
 *
 * <p>列表不会作为表达式结果出现（只能作为变量值传给 {@code contains}）；
 * 顶层结果为列表时求值直接报 {@code SCRIPT_TYPE}。</p>
 */
public final class ExpressionValue {

    /** 值类型。 */
    public enum Kind {
        /** 双精度数值。 */
        NUMBER,
        /** 布尔值。 */
        BOOLEAN,
        /** 字符串。 */
        STRING
    }

    private final Kind kind;
    private final double number;
    private final boolean bool;
    private final String text;

    private ExpressionValue(Kind kind, double number, boolean bool, String text) {
        this.kind = kind;
        this.number = number;
        this.bool = bool;
        this.text = text;
    }

    /** 构造数值结果；非有限数（NaN/Infinity）直接拒绝。 */
    public static ExpressionValue number(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("expression number must be finite");
        }
        return new ExpressionValue(Kind.NUMBER, value, false, null);
    }

    /** 构造布尔结果。 */
    public static ExpressionValue bool(boolean value) {
        return new ExpressionValue(Kind.BOOLEAN, 0.0D, value, null);
    }

    /** 构造字符串结果。 */
    public static ExpressionValue string(String value) {
        Objects.requireNonNull(value, "value");
        return new ExpressionValue(Kind.STRING, 0.0D, false, value);
    }

    /** 值类型。 */
    public Kind kind() {
        return kind;
    }

    public boolean isNumber() {
        return kind == Kind.NUMBER;
    }

    public boolean isBoolean() {
        return kind == Kind.BOOLEAN;
    }

    public boolean isString() {
        return kind == Kind.STRING;
    }

    /** 取数值；类型不符抛 {@link IllegalStateException}。 */
    public double asNumber() {
        if (kind != Kind.NUMBER) {
            throw new IllegalStateException("expression value is " + kind + ", not NUMBER");
        }
        return number;
    }

    /** 取布尔值；类型不符抛 {@link IllegalStateException}。 */
    public boolean asBoolean() {
        if (kind != Kind.BOOLEAN) {
            throw new IllegalStateException("expression value is " + kind + ", not BOOLEAN");
        }
        return bool;
    }

    /** 取字符串；类型不符抛 {@link IllegalStateException}。 */
    public String asString() {
        if (kind != Kind.STRING) {
            throw new IllegalStateException("expression value is " + kind + ", not STRING");
        }
        return text;
    }

    /** 原始 JDK 值：{@link Double}、{@link Boolean} 或 {@link String}。 */
    public Object raw() {
        return switch (kind) {
            case NUMBER -> number;
            case BOOLEAN -> bool;
            case STRING -> text;
        };
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ExpressionValue value) || value.kind != kind) {
            return false;
        }
        return switch (kind) {
            case NUMBER -> Double.compare(number, value.number) == 0;
            case BOOLEAN -> bool == value.bool;
            case STRING -> text.equals(value.text);
        };
    }

    @Override
    public int hashCode() {
        return switch (kind) {
            case NUMBER -> Double.hashCode(number);
            case BOOLEAN -> Boolean.hashCode(bool);
            case STRING -> text.hashCode();
        };
    }

    @Override
    public String toString() {
        return switch (kind) {
            case NUMBER -> "ExpressionValue[NUMBER " + number + "]";
            case BOOLEAN -> "ExpressionValue[BOOLEAN " + bool + "]";
            case STRING -> "ExpressionValue[STRING \"" + text + "\"]";
        };
    }
}
