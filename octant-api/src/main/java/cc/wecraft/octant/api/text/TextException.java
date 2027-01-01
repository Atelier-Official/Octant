package cc.wecraft.octant.api.text;

import java.util.List;
import java.util.Objects;

/**
 * 文本解析失败。
 *
 * <p>不是所有失败都要抛异常：`strict: false` 时实现可以降级并保留诊断。
 * 但只要抛出本异常，调用方就必须把 {@link #diagnostics()} 当作排障依据，
 * 而不是只取 getMessage 的摘要。</p>
 */
public class TextException extends RuntimeException {

    private final List<TextDiagnostic> diagnostics;

    public TextException(String message, List<TextDiagnostic> diagnostics) {
        super(message);
        this.diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public List<TextDiagnostic> diagnostics() {
        return diagnostics;
    }

    /** 把诊断压成一行，适合命令回显；完整诊断仍保留在列表里。 */
    public String summary() {
        return diagnostics.isEmpty() ? getMessage() : diagnostics.get(0).format();
    }
}
