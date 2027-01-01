package cc.wecraft.octant.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次离线 lint 的完整报告。
 */
public final class LintReport {

    private final String root;
    private final int filesScanned;
    private final int skillsLoaded;
    private final int animationsLoaded;
    private final int presetCount;
    private final int recipesLoaded;
    private final int assetsLoaded;
    private final List<LintIssue> issues;

    public LintReport(String root, int filesScanned, int skillsLoaded, int animationsLoaded,
                      int presetCount, int recipesLoaded, int assetsLoaded, List<LintIssue> issues) {
        this.root = root == null ? "" : root;
        this.filesScanned = Math.max(0, filesScanned);
        this.skillsLoaded = Math.max(0, skillsLoaded);
        this.animationsLoaded = Math.max(0, animationsLoaded);
        this.presetCount = Math.max(0, presetCount);
        this.recipesLoaded = Math.max(0, recipesLoaded);
        this.assetsLoaded = Math.max(0, assetsLoaded);
        this.issues = List.copyOf(issues == null ? List.of() : issues);
    }

    public String root() {
        return root;
    }

    public int filesScanned() {
        return filesScanned;
    }

    public int skillsLoaded() {
        return skillsLoaded;
    }

    public int animationsLoaded() {
        return animationsLoaded;
    }

    public int presetCount() {
        return presetCount;
    }

    public int recipesLoaded() {
        return recipesLoaded;
    }

    public int assetsLoaded() {
        return assetsLoaded;
    }

    public List<LintIssue> issues() {
        return issues;
    }

    public int errorCount() {
        return (int) issues.stream().filter(issue -> issue.severity() == LintIssue.Severity.ERROR).count();
    }

    public int warningCount() {
        return (int) issues.stream().filter(issue -> issue.severity() == LintIssue.Severity.WARNING).count();
    }

    public boolean hasErrors() {
        return errorCount() > 0;
    }

    public boolean ok(boolean strict) {
        return strict ? errorCount() == 0 && warningCount() == 0 : errorCount() == 0;
    }

    /** 退出码约定：0 通过；1 存在 lint 错误（strict 下含告警）；2 由调用方用于用法/IO 错误。 */
    public int exitCode(boolean strict) {
        return ok(strict) ? 0 : 1;
    }

    public String formatText(boolean strict, String version) {
        StringBuilder out = new StringBuilder();
        out.append("OCTANT LINT ").append(version).append(" root=").append(root).append('\n');
        for (LintIssue issue : issues) {
            out.append("  ").append(issue.formatText()).append('\n');
        }
        out.append("files=").append(filesScanned)
                .append(" skills=").append(skillsLoaded)
                .append(" animations=").append(animationsLoaded)
                .append(" presets=").append(presetCount)
                .append(" recipes=").append(recipesLoaded)
                .append(" assets=").append(assetsLoaded)
                .append(" errors=").append(errorCount())
                .append(" warnings=").append(warningCount())
                .append('\n');
        if (ok(strict)) {
            out.append("octant-lint: OK");
            if (warningCount() > 0) {
                out.append(" (").append(warningCount()).append(" warning(s), use --strict to fail on warnings)");
            }
        } else if (hasErrors()) {
            out.append("octant-lint: FAILED (").append(errorCount()).append(" error(s), ")
                    .append(warningCount()).append(" warning(s))");
        } else {
            out.append("octant-lint: FAILED (strict: ").append(warningCount()).append(" warning(s))");
        }
        return out.toString();
    }

    public Map<String, Object> toMap(boolean strict, String version) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("tool", "octant-lint");
        map.put("version", version);
        map.put("command", "lint");
        map.put("root", root);
        map.put("strict", strict);
        map.put("files", filesScanned);
        map.put("skills", skillsLoaded);
        map.put("animations", animationsLoaded);
        map.put("presets", presetCount);
        map.put("recipes", recipesLoaded);
        map.put("assets", assetsLoaded);
        map.put("errors", errorCount());
        map.put("warnings", warningCount());
        map.put("ok", ok(strict));
        List<Object> issueList = new ArrayList<>(issues.size());
        for (LintIssue issue : issues) {
            issueList.add(issue.toMap());
        }
        map.put("issues", issueList);
        return map;
    }

    public String toJson(boolean strict, String version) {
        return Json.stringify(toMap(strict, version));
    }
}
