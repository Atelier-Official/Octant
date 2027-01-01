package cc.wecraft.octant.api.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 子命令节点。
 *
 * <p>子命令可以继续挂子命令，形成 {@code /root group action} 这种层级；每一层
 * 只匹配一个 token。没有 {@code handler} 的节点会被当作“分组”，执行时展示
 * 它自己的子命令菜单。</p>
 *
 * <p>{@code usage} 只写参数部分（例如 {@code <player> <amount>}），不要把根命令
 * 重复写进来；菜单渲染时统一拼成 {@code /root group <player> <amount>}。</p>
 */
public final class SubcommandSpec {

    private final String name;
    private final List<String> aliases;
    private final String permission;
    private final String description;
    private final String usage;
    private final boolean hidden;
    private final CommandHandler handler;
    private final CommandCompleter completer;
    private final List<SubcommandSpec> children;

    private SubcommandSpec(Builder builder) {
        this.name = CommandNames.normalize(builder.name);
        this.aliases = CommandNames.aliases(name, builder.aliases.toArray(String[]::new));
        this.permission = blankToNull(builder.permission);
        this.description = builder.description == null ? "" : builder.description;
        this.usage = builder.usage == null ? "" : builder.usage;
        this.hidden = builder.hidden;
        this.handler = builder.handler;
        this.completer = builder.completer;
        this.children = List.copyOf(builder.children);
        CommandNames.uniqueSiblings(children);
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    public String name() {
        return name;
    }

    public List<String> aliases() {
        return aliases;
    }

    /** 继承父节点权限时返回 null。 */
    public String permission() {
        return permission;
    }

    public String description() {
        return description;
    }

    public String usage() {
        return usage;
    }

    public boolean hidden() {
        return hidden;
    }

    /** 分组节点可能没有处理器。 */
    public CommandHandler handler() {
        return handler;
    }

    /** 补全器可以为 null；此时只补全子命令名。 */
    public CommandCompleter completer() {
        return completer;
    }

    public List<SubcommandSpec> children() {
        return children;
    }

    /** 按规范名或别名查找直接子节点。 */
    public Optional<SubcommandSpec> child(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.toLowerCase(java.util.Locale.ROOT);
        for (SubcommandSpec child : children) {
            if (child.name.equals(normalized) || child.aliases.contains(normalized)) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 可变构造器；build 后所有集合做不可变拷贝。 */
    public static final class Builder {

        private final String name;
        private final List<String> aliases = new ArrayList<>();
        private final List<SubcommandSpec> children = new ArrayList<>();
        private String permission;
        private String description;
        private String usage;
        private boolean hidden;
        private CommandHandler handler;
        private CommandCompleter completer;

        private Builder(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        public Builder aliases(String... values) {
            if (values != null) {
                for (String value : values) {
                    if (value != null && !value.isBlank()) {
                        aliases.add(value);
                    }
                }
            }
            return this;
        }

        public Builder permission(String value) {
            this.permission = value;
            return this;
        }

        public Builder description(String value) {
            this.description = value;
            return this;
        }

        public Builder usage(String value) {
            this.usage = value;
            return this;
        }

        /** 隐藏节点不进入菜单与补全，但仍可直接执行；用于内部/兼容命令。 */
        public Builder hidden(boolean value) {
            this.hidden = value;
            return this;
        }

        public Builder handler(CommandHandler value) {
            this.handler = value;
            return this;
        }

        public Builder completer(CommandCompleter value) {
            this.completer = value;
            return this;
        }

        public Builder child(SubcommandSpec value) {
            this.children.add(Objects.requireNonNull(value, "child"));
            return this;
        }

        public Builder children(Iterable<SubcommandSpec> values) {
            if (values != null) {
                for (SubcommandSpec value : values) {
                    child(value);
                }
            }
            return this;
        }

        public SubcommandSpec build() {
            return new SubcommandSpec(this);
        }
    }
}
