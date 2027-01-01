package cc.wecraft.octant.api.text;

import java.util.Objects;

/**
 * 一条文本诊断。
 *
 * <p>诊断码是稳定的机器接口，消息是给人看的。行号从 1 开始，列号按 UTF-16
 * 字符位置计算；多行模板逐行定位。`TEXT00x` 的完整列表见文档 14。</p>
 */
public record TextDiagnostic(String code, int line, int column, String message, String suggestion) {

    public TextDiagnostic {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        if (line < 0 || column < 0) {
            throw new IllegalArgumentException("line/column must be non-negative");
        }
    }

    /** 统一格式：{@code TEXT00x line:column message → suggestion}。 */
    public String format() {
        StringBuilder out = new StringBuilder()
                .append(code).append(' ')
                .append(line).append(':').append(column)
                .append(' ').append(message);
        if (suggestion != null && !suggestion.isBlank()) {
            out.append(" → ").append(suggestion);
        }
        return out.toString();
    }
}
