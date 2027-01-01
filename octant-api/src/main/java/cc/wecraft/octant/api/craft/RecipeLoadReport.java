package cc.wecraft.octant.api.craft;

import java.util.List;

/**
 * 一次配方配置加载的结果。
 *
 * <p>加载失败按条目隔离：单条配方解析失败只跳过该条，不丢弃同文件的其他配方。
 * {@code problems} 每项形如 {@code <文件>#<配方键>: 原因}，用于控制台与命令诊断。</p>
 *
 * @param loaded  新注册的配方数
 * @param removed 重载时移除的旧配置配方数（业务 API 注册的配方不受影响）
 * @param failed  解析失败或被跳过的配方/文件数
 * @param problems 诊断列表，按发现顺序排列
 */
public record RecipeLoadReport(int loaded, int removed, int failed, List<String> problems) {

    public RecipeLoadReport {
        problems = List.copyOf(problems == null ? List.of() : problems);
    }

    public static RecipeLoadReport empty() {
        return new RecipeLoadReport(0, 0, 0, List.of());
    }

    public boolean clean() {
        return failed == 0 && problems.isEmpty();
    }

    /** 单行摘要，便于日志与命令回复。 */
    public String summary() {
        return "loaded=" + loaded + ", removed=" + removed + ", failed=" + failed;
    }
}
