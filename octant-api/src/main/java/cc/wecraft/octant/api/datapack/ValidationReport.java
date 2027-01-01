package cc.wecraft.octant.api.datapack;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 数据包校验报告。
 *
 * <p>{@link #valid()} 由问题列表推导，不单独保存一个可能与列表矛盾的布尔值。</p>
 */
public record ValidationReport(List<ValidationIssue> issues) {

    public ValidationReport {
        issues = List.copyOf(issues);
    }

    public static ValidationReport ok() {
        return new ValidationReport(List.of());
    }

    public boolean valid() {
        return issues.stream().noneMatch(issue -> issue.severity() == ValidationSeverity.ERROR);
    }

    public List<ValidationIssue> errors() {
        return issues.stream()
                .filter(issue -> issue.severity() == ValidationSeverity.ERROR)
                .toList();
    }

    public List<ValidationIssue> warnings() {
        return issues.stream()
                .filter(issue -> issue.severity() == ValidationSeverity.WARNING)
                .toList();
    }

    /** 首个错误的可读摘要；全部通过时返回 {@code datapack validation passed}。 */
    public String summary() {
        if (valid()) {
            return warnings().isEmpty()
                    ? "datapack validation passed"
                    : "datapack validation passed with " + warnings().size() + " warning(s)";
        }
        List<ValidationIssue> errors = errors();
        return errors.stream()
                .limit(5)
                .map(issue -> issue.path().isEmpty()
                        ? issue.message()
                        : issue.path() + ": " + issue.message())
                .collect(Collectors.joining("; "));
    }
}
