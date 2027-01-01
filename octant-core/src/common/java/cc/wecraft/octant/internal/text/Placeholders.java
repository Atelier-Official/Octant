package cc.wecraft.octant.internal.text;

import java.util.Map;

/**
 * 占位符替换工具。
 *
 * <p>只做纯文本替换，绝不把替换结果再送进解析器。支持文档 14 的两种形式：
 * {@code {key}} 与 {@code %papi_key%}。未知键保留原样，便于发现漏配；
 * 已知键为 null 时替换为空串。</p>
 */
final class Placeholders {

    private Placeholders() {
    }

    static String apply(String raw, Map<String, String> values) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if (values == null || values.isEmpty()) {
            return raw;
        }
        String result = raw;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            String value = entry.getValue() == null ? "" : entry.getValue();
            String braced = "{" + key + "}";
            String percent = "%" + key + "%";
            // String.replace 是字面替换，不能再调用 Matcher.quoteReplacement，
            // 否则值里的 $ 或 \ 会被错误地加上转义反斜杠。
            result = result.replace(braced, value);
            result = result.replace(percent, value);
        }
        return result;
    }
}
