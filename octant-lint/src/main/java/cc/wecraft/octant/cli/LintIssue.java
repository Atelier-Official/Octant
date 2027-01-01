package cc.wecraft.octant.cli;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一条离线校验诊断。文件路径统一相对 root 使用正斜杠，键路径与 YAML/编译器路径一致。
 *
 * @param severity ERROR / WARNING
 * @param code     稳定诊断码（ACT/PRESET 复用运行时稳定码，结构性问题用 LINT_ 前缀）
 * @param file     root 相对文件路径
 * @param path     文件内键路径，可为空（文件级问题）
 * @param line     1 起行号；未知为 0
 * @param message  面向策划/服主的中文说明
 * @param suggestion 可选修复建议
 */
public record LintIssue(
        Severity severity,
        String code,
        String file,
        String path,
        int line,
        String message,
        String suggestion
) {

    public enum Severity {
        ERROR,
        WARNING
    }

    public LintIssue {
        severity = Objects.requireNonNull(severity, "severity");
        code = code == null || code.isBlank() ? "LINT_UNKNOWN" : code;
        file = file == null ? "" : file;
        path = path == null ? "" : path;
        line = Math.max(0, line);
        message = message == null ? "" : message;
        suggestion = suggestion == null ? "" : suggestion;
    }

    public static LintIssue error(String code, String file, String path, int line, String message) {
        return new LintIssue(Severity.ERROR, code, file, path, line, message, "");
    }

    public static LintIssue error(String code, String file, String path, int line, String message, String suggestion) {
        return new LintIssue(Severity.ERROR, code, file, path, line, message, suggestion);
    }

    public static LintIssue warning(String code, String file, String path, int line, String message) {
        return new LintIssue(Severity.WARNING, code, file, path, line, message, "");
    }

    public static LintIssue warning(String code, String file, String path, int line, String message, String suggestion) {
        return new LintIssue(Severity.WARNING, code, file, path, line, message, suggestion);
    }

    /** 单行文本格式：`[ERROR] ACT001 action/skills/x.yml:12:9 pipeline[0].nope: 消息；建议：...` */
    public String formatText() {
        StringBuilder out = new StringBuilder();
        out.append('[').append(severity.name()).append("] ");
        out.append(code).append(' ');
        out.append(file);
        if (line > 0) {
            out.append(':').append(line);
        }
        if (!path.isEmpty()) {
            out.append(" ").append(path);
        }
        out.append(": ").append(message);
        if (!suggestion.isEmpty()) {
            out.append("；建议：").append(suggestion);
        }
        return out.toString();
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("severity", severity.name());
        map.put("code", code);
        map.put("file", file);
        map.put("path", path);
        map.put("line", line);
        map.put("message", message);
        map.put("suggestion", suggestion);
        return map;
    }
}
