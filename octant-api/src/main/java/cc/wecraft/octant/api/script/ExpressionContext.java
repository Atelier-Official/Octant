package cc.wecraft.octant.api.script;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 表达式变量上下文：不可变的「变量名 → 值」映射。
 *
 * <p>允许的值类型：{@link Number}（归一化为有限 {@link Double}）、
 * {@link Boolean}、字符串（{@link CharSequence}/{@link Character} 归一化为
 * {@link String}），以及元素为数字/布尔/字符串的 {@link Collection}（归一化为
 * 不可变列表，供 {@code contains} 使用）。值为 {@code null} 表示未提供该变量。
 * 其它类型直接抛 {@link IllegalArgumentException}，避免把对象图带进求值器。</p>
 */
public final class ExpressionContext {

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final ExpressionContext EMPTY = new ExpressionContext(Map.of());

    private final Map<String, Object> values;

    private ExpressionContext(Map<String, Object> values) {
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** 空上下文。 */
    public static ExpressionContext empty() {
        return EMPTY;
    }

    /** 单变量上下文。 */
    public static ExpressionContext of(String name, Object value) {
        return builder().put(name, value).build();
    }

    /** 从映射构造。 */
    public static ExpressionContext of(Map<String, ?> variables) {
        return builder().putAll(variables).build();
    }

    /** 新建构建器。 */
    public static Builder builder() {
        return new Builder();
    }

    /** 只读变量表；值为归一化后的 Double / Boolean / String / List。 */
    public Map<String, Object> variables() {
        return values;
    }

    /** 取变量原始值；不存在返回 {@code null}。 */
    public Object get(String name) {
        return name == null ? null : values.get(name);
    }

    /** 是否提供了该变量。 */
    public boolean contains(String name) {
        return name != null && values.containsKey(name);
    }

    /** 复制出一个构建器，便于基于现有上下文追加变量。 */
    public Builder toBuilder() {
        Builder builder = new Builder();
        builder.values.putAll(values);
        return builder;
    }

    /** 变量上下文构建器；同名变量后写覆盖先写。 */
    public static final class Builder {

        private final Map<String, Object> values = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * 写入一个变量；值为 {@code null} 时移除同名变量。
         *
         * @throws IllegalArgumentException 变量名非法或值类型不支持
         */
        public Builder put(String name, Object value) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("variable name must not be blank");
            }
            String key = name.trim();
            if (!NAME.matcher(key).matches()) {
                throw new IllegalArgumentException("invalid variable name: " + key);
            }
            if (value == null) {
                values.remove(key);
                return this;
            }
            values.put(key, normalize(key, value));
            return this;
        }

        /** 批量写入；{@code null} 映射忽略。 */
        public Builder putAll(Map<String, ?> variables) {
            if (variables != null) {
                variables.forEach(this::put);
            }
            return this;
        }

        /** 构建不可变上下文。 */
        public ExpressionContext build() {
            return values.isEmpty() ? EMPTY : new ExpressionContext(values);
        }

        private static Object normalize(String name, Object value) {
            if (value instanceof Number number) {
                double d = number.doubleValue();
                if (!Double.isFinite(d)) {
                    throw new IllegalArgumentException("variable " + name + " must be a finite number");
                }
                return d;
            }
            if (value instanceof Boolean bool) {
                return bool;
            }
            if (value instanceof CharSequence text) {
                return text.toString();
            }
            if (value instanceof Character character) {
                return character.toString();
            }
            if (value instanceof Collection<?> collection) {
                java.util.ArrayList<Object> items = new java.util.ArrayList<>(collection.size());
                for (Object element : collection) {
                    if (element == null) {
                        continue;
                    }
                    if (element instanceof Number elementNumber) {
                        double d = elementNumber.doubleValue();
                        if (!Double.isFinite(d)) {
                            throw new IllegalArgumentException("variable " + name + " contains non-finite number");
                        }
                        items.add(d);
                    } else if (element instanceof Boolean || element instanceof CharSequence || element instanceof Character) {
                        items.add(element instanceof Character character
                                ? character.toString()
                                : element instanceof CharSequence text ? text.toString() : element);
                    } else {
                        throw new IllegalArgumentException("unsupported list element type for variable "
                                + name + ": " + element.getClass().getSimpleName());
                    }
                }
                return List.copyOf(items);
            }
            throw new IllegalArgumentException("unsupported variable type for " + name + ": "
                    + value.getClass().getSimpleName()
                    + " (allowed: Number, Boolean, String, Collection<String|Number|Boolean>)");
        }
    }
}
