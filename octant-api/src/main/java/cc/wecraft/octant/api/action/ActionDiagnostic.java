package cc.wecraft.octant.api.action;

/**
 * 一条编译诊断。
 *
 * @param code       稳定的诊断码，例如 {@code ACT001}
 * @param path       技能文档内的路径，例如 {@code pipeline[2].damage.amount}
 * @param message    面向开发者的说明
 * @param suggestion 可选的修复建议，没有时为空字符串
 * @param line       YAML 行号，1 起；没有行索引时为 0
 */
public record ActionDiagnostic(String code, String path, String message, String suggestion, int line) {

    public ActionDiagnostic {
        code = code == null ? "ACT000" : code;
        path = path == null ? "" : path;
        message = message == null ? "" : message;
        suggestion = suggestion == null ? "" : suggestion;
        line = Math.max(0, line);
    }

    /** 兼容未接行索引的调用方。 */
    public ActionDiagnostic(String code, String path, String message, String suggestion) {
        this(code, path, message, suggestion, 0);
    }

    /** 单行诊断，方便命令和日志直接输出。 */
    public String format() {
        String where = path.isBlank() ? "" : " @" + path;
        if (line > 0) {
            where += ":" + line;
        }
        String fix = suggestion.isBlank() ? "" : "；建议：" + suggestion;
        return code + where + " " + message + fix;
    }
}
