package cc.wecraft.octant.api.datapack;

import java.util.Objects;

/**
 * 一条数据包校验问题。
 *
 * @param severity 级别；{@link ValidationSeverity#ERROR} 会阻止安装
 * @param code     稳定问题码，便于下游按类型处理
 * @param path     相对数据包路径；与整个包相关时为空字符串
 * @param message  可读诊断
 */
public record ValidationIssue(ValidationSeverity severity, String code, String path, String message) {

    public ValidationIssue {
        severity = Objects.requireNonNull(severity, "severity");
        code = Objects.requireNonNullElse(code, "");
        path = Objects.requireNonNullElse(path, "");
        message = Objects.requireNonNullElse(message, "");
    }

    public static ValidationIssue error(String code, String path, String message) {
        return new ValidationIssue(ValidationSeverity.ERROR, code, path, message);
    }

    public static ValidationIssue warning(String code, String path, String message) {
        return new ValidationIssue(ValidationSeverity.WARNING, code, path, message);
    }
}
