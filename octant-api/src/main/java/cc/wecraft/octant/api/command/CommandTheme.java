package cc.wecraft.octant.api.command;

import java.util.Objects;

/**
 * 命令菜单主题。
 *
 * <p>颜色值既可以是十六进制（{@code #7C6CFF}），也可以是 MiniMessage 认的
 * 颜色名（{@code gold}、{@code aqua}）。核心渲染时会把它拼成颜色标签，
 * 所以调用方不要在这里写完整的 {@code <red>} 标签。</p>
 *
 * <p>{@code pageSize} 控制聊天菜单每页条目数。默认 8 是聊天窗口在 1080p、
 * 默认 GUI 缩放下的舒适上限；诊断命令把它调小到 3，便于实际验证翻页。</p>
 */
public record CommandTheme(
        String titleStart,
        String titleEnd,
        String primary,
        String secondary,
        String muted,
        String border,
        String error,
        String success,
        int pageSize
) {

    private static final int MIN_PAGE_SIZE = 3;
    private static final int MAX_PAGE_SIZE = 20;

    public CommandTheme {
        requireColor(titleStart, "titleStart");
        requireColor(titleEnd, "titleEnd");
        requireColor(primary, "primary");
        requireColor(secondary, "secondary");
        requireColor(muted, "muted");
        requireColor(border, "border");
        requireColor(error, "error");
        requireColor(success, "success");
        if (pageSize < MIN_PAGE_SIZE || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException(
                    "pageSize must be between " + MIN_PAGE_SIZE + " and " + MAX_PAGE_SIZE);
        }
    }

    /**
     * 默认深色主题：紫到青的标题渐变，正文冷白，辅助信息灰紫。
     */
    public static CommandTheme defaults() {
        return new CommandTheme(
                "#7C6CFF",
                "#57E6FF",
                "#F4F4FF",
                "#C8C8D8",
                "#8A8AA0",
                "#3A3A5A",
                "#FF6B6B",
                "#63E6A6",
                8
        );
    }

    /** 在默认主题上只改每页条目数，避免调用方重复写八个颜色。 */
    public static CommandTheme defaults(int pageSize) {
        return defaults().withPageSize(pageSize);
    }

    /** 返回一个只改 pageSize 的新主题，record 本身保持不可变。 */
    public CommandTheme withPageSize(int newPageSize) {
        return new CommandTheme(titleStart, titleEnd, primary, secondary,
                muted, border, error, success, newPageSize);
    }

    private static void requireColor(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
