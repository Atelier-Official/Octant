package cc.wecraft.octant.api.command;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 命令名/别名校验。
 *
 * <p>包内工具，不对外暴露。限制为小写字母、数字、下划线、短横线，长度 1–32：
 * 这既避开 Bukkit 命令名大小写与命名空间的坑，也避免把空格、冒号带进
 * CommandMap 的 fallback prefix。</p>
 */
final class CommandNames {

    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");

    private CommandNames() {
    }

    static String normalize(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("command name must not be null");
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (!ID.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "invalid command name '" + raw + "': use [a-z0-9_-], 1-32 chars");
        }
        return value;
    }

    /**
     * 规范化别名并去重；别名不能等于主名，否则 Bukkit 注册时会产生重复标签。
     */
    static List<String> aliases(String primary, String... rawAliases) {
        if (rawAliases == null || rawAliases.length == 0) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (String raw : rawAliases) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String alias = normalize(raw);
            if (alias.equals(primary)) {
                throw new IllegalArgumentException("alias must differ from command name: " + alias);
            }
            values.add(alias);
        }
        return List.copyOf(new ArrayList<>(values));
    }

    /**
     * 同一层节点内不允许重名，也不允许 A 的别名撞上 B 的主名。
     * 这里只做节点表校验，主命令与子命令之间的跨层冲突由注册实现检查。
     */
    static void uniqueSiblings(List<SubcommandSpec> children) {
        Set<String> all = new LinkedHashSet<>();
        for (SubcommandSpec child : children) {
            if (!all.add(child.name())) {
                throw new IllegalArgumentException("duplicate subcommand name: " + child.name());
            }
            for (String alias : child.aliases()) {
                if (!all.add(alias)) {
                    throw new IllegalArgumentException("duplicate subcommand alias: " + alias);
                }
            }
        }
    }
}
