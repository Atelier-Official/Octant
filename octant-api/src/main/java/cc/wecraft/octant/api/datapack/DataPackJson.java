package cc.wecraft.octant.api.datapack;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;

/**
 * 极小的 JSON 序列化器，供 datapack 强类型 Builder 使用。
 *
 * <p>API 模块不依赖 Gson，也不把 Map 直接暴露给下游；所有 Builder 最终都经这里
 * 输出稳定、可校验的 JSON。只接受 String、Number、Boolean、null、Map、Collection，
 * 其他类型直接失败，避免悄悄调用不可控的 {@code toString()}。</p>
 */
final class DataPackJson {

    private DataPackJson() {
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        append(out, value);
        return out.append('\n').toString();
    }

    private static void append(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
            return;
        }
        if (value instanceof CharSequence text) {
            out.append('"').append(DataPackBuilder.jsonEscape(text.toString())).append('"');
            return;
        }
        if (value instanceof Number number) {
            if (number instanceof Double d && (d.isNaN() || d.isInfinite())
                    || number instanceof Float f && (f.isNaN() || f.isInfinite())) {
                throw new IllegalArgumentException("JSON number must be finite: " + number);
            }
            out.append(number);
            return;
        }
        if (value instanceof Boolean bool) {
            out.append(bool);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            out.append('{');
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (index++ > 0) {
                    out.append(',');
                }
                if (!(entry.getKey() instanceof CharSequence key)) {
                    throw new IllegalArgumentException("JSON object key must be text: " + entry.getKey());
                }
                out.append('"').append(DataPackBuilder.jsonEscape(key.toString())).append('"')
                        .append(':');
                append(out, entry.getValue());
            }
            out.append('}');
            return;
        }
        if (value instanceof Collection<?> collection) {
            out.append('[');
            int index = 0;
            for (Object element : collection) {
                if (index++ > 0) {
                    out.append(',');
                }
                append(out, element);
            }
            out.append(']');
            return;
        }
        throw new IllegalArgumentException("unsupported JSON value: "
                + Objects.requireNonNullElse(value.getClass().getName(), "null"));
    }
}
