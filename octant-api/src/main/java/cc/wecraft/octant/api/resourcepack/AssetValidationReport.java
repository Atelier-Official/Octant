package cc.wecraft.octant.api.resourcepack;

import java.util.List;

/**
 * 资产校验报告。
 *
 * @param issues      按“清单条目顺序 → 孤儿贴图（按路径排序）→ 包体积”产生的不可变问题列表
 * @param items       清单条目数
 * @param textures    已存在且已检查的清单贴图数
 * @param packBytes   资源包全部文件字节总数
 * @param budgetBytes 本次校验使用的整包预算
 */
public record AssetValidationReport(
        List<AssetIssue> issues,
        int items,
        int textures,
        long packBytes,
        long budgetBytes
) {

    public AssetValidationReport {
        issues = List.copyOf(issues);
        if (items < 0 || textures < 0 || packBytes < 0 || budgetBytes < 0) {
            throw new IllegalArgumentException("validation counters must not be negative");
        }
    }

    /** 仅包含 ERROR 级别的问题。 */
    public List<AssetIssue> errors() {
        return issues.stream().filter(AssetIssue::error).toList();
    }

    /** 仅包含 WARNING 级别的问题。 */
    public List<AssetIssue> warnings() {
        return issues.stream().filter(issue -> !issue.error()).toList();
    }

    /** 没有 ERROR 即通过；WARNING 不阻止通过。 */
    public boolean valid() {
        return errors().isEmpty();
    }

    public int errorCount() {
        return errors().size();
    }

    public int warningCount() {
        return warnings().size();
    }

    /** 是否包含指定问题码。 */
    public boolean hasIssue(String code) {
        return issues.stream().anyMatch(issue -> issue.code().equals(code));
    }

    /** 指定问题码出现次数。 */
    public int count(String code) {
        return (int) issues.stream().filter(issue -> issue.code().equals(code)).count();
    }
}
