package cc.wecraft.octant.internal.command;

import cc.wecraft.octant.api.command.CommandSource;
import cc.wecraft.octant.api.command.CommandSpec;
import cc.wecraft.octant.api.command.CommandText;
import cc.wecraft.octant.api.command.CommandTheme;
import cc.wecraft.octant.api.command.SubcommandSpec;

import java.util.ArrayList;
import java.util.List;

/**
 * 聊天命令菜单渲染器。
 *
 * <p>布局刻意用“单行一条命令”而不是卡片式多行：Minecraft 聊天窗在默认缩放
 * 下每行容量有限，多行条目会把一页撑到 20+ 行，翻页反而更难读。标题、边框、
 * 条目、页脚四段固定结构，颜色全部来自 {@link CommandTheme}。</p>
 *
 * <p>分页按钮是 MiniMessage 的 {@code click:run_command}，控制台执行时只会
 * 看到文字、不会触发点击；玩家在聊天栏点击即可翻页。</p>
 */
final class CommandMenuRenderer {

    private static final String RULE = "━━━━━━━━━━━━━━━━━━━━━━━━━━━━";
    private static final String THIN_RULE = "────────────────────────────";

    private final CommandTextRenderer text;

    CommandMenuRenderer(CommandTextRenderer text) {
        this.text = text;
    }

    void render(CommandSource source, CommandSpec root, SubcommandSpec node,
                List<String> path, String label, int requestedPage) {
        CommandTheme theme = root.theme();
        List<SubcommandSpec> children = node == null ? root.subcommands() : node.children();
        String base = commandPath(label, path);

        List<Entry> entries = new ArrayList<>();
        for (SubcommandSpec child : children) {
            if (child.hidden() || !allowed(source, child.permission())) {
                continue;
            }
            entries.add(new Entry(
                    base + " " + child.name(),
                    child.description(),
                    child.usage(),
                    child.aliases(),
                    !child.children().isEmpty() && child.handler() == null
            ));
        }
        if (!hasExplicitHelp(children)) {
            entries.add(new Entry(
                    base + " help",
                    "查看命令菜单",
                    "[页码]",
                    List.of(),
                    false
            ));
        }

        int pageSize = theme.pageSize();
        int pages = Math.max(1, (entries.size() + pageSize - 1) / pageSize);
        int page = Math.max(1, Math.min(requestedPage, pages));
        int from = (page - 1) * pageSize;
        int to = Math.min(from + pageSize, entries.size());

        StringBuilder out = new StringBuilder(512);
        out.append(color(theme.border())).append(RULE).append('\n');
        out.append("<gradient:").append(theme.titleStart()).append(':').append(theme.titleEnd())
                .append("><bold>  ").append(text.escape(base)).append("  </bold></gradient>\n");
        String description = node == null ? root.description() : node.description();
        if (!description.isBlank()) {
            out.append(color(theme.muted())).append(text.escape(description)).append('\n');
        }
        out.append(color(theme.border())).append(RULE).append('\n');

        if (entries.isEmpty()) {
            out.append(color(theme.muted())).append("没有可展示的子命令。\n");
        } else {
            for (int i = from; i < to; i++) {
                Entry entry = entries.get(i);
                out.append(color(theme.border())).append("▸ ")
                        .append(link(theme.primary(), entry.invocation, entry.invocation));
                if (!entry.usage.isBlank()) {
                    out.append(color(theme.secondary())).append(' ')
                            .append(text.escape(entry.usage));
                }
                if (!entry.description.isBlank()) {
                    out.append(color(theme.muted())).append("  — ")
                            .append(text.escape(entry.description));
                }
                if (!entry.aliases.isEmpty()) {
                    out.append(color(theme.muted())).append("  （别名: ")
                            .append(text.escape(String.join(", ", entry.aliases)))
                            .append("）");
                }
                if (entry.group) {
                    out.append(color(theme.muted())).append("  [分组]");
                }
                out.append('\n');
            }
        }

        out.append(color(theme.border())).append(THIN_RULE).append('\n');
        String previous = page > 1
                ? link(theme.success(), base + " help " + (page - 1), "‹ 上一页")
                : color(theme.muted()) + "‹ 上一页";
        String next = page < pages
                ? link(theme.success(), base + " help " + (page + 1), "下一页 ›")
                : color(theme.muted()) + "下一页 ›";
        out.append(color(theme.muted())).append("第 ").append(page).append('/').append(pages)
                .append(" 页    ").append(previous).append("    ").append(next).append('\n');

        source.send(CommandText.mini(out.toString()));
    }

    private String link(String color, String command, String display) {
        String safeCommand = command.replace("'", "\\'");
        return "<click:run_command:'" + safeCommand + "'>"
                + "<hover:show_text:'点击执行 " + text.escape(command) + "'>"
                + color(color) + text.escape(display)
                + "</hover></click>";
    }

    private static String color(String value) {
        // 主题值既可以是 #RRGGBB，也可以是 gold 这类命名色；两种都直接包成标签。
        return "<" + value + ">";
    }

    private static boolean allowed(CommandSource source, String permission) {
        return source.hasPermission(permission) || source.isOp();
    }

    private static boolean hasExplicitHelp(List<SubcommandSpec> children) {
        for (SubcommandSpec child : children) {
            if ("help".equals(child.name()) || child.aliases().contains("help")) {
                return true;
            }
        }
        return false;
    }

    private static String commandPath(String label, List<String> path) {
        String base = "/" + label;
        return path.isEmpty() ? base : base + " " + String.join(" ", path);
    }

    private record Entry(
            String invocation,
            String description,
            String usage,
            List<String> aliases,
            boolean group
    ) {
    }
}
