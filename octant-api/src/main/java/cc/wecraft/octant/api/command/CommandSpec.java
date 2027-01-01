package cc.wecraft.octant.api.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 根命令规格。
 *
 * <p>一个 {@code CommandSpec} 对应一个 Bukkit 根标签（可带别名），子命令树由
 * 它自己持有。规格是不可变对象：注册后不能被原地修改，热更新应重新 build
 * 并重新注册，避免运行中的命令树出现半旧半新的状态。</p>
 */
public final class CommandSpec {

    private final String name;
    private final List<String> aliases;
    private final String permission;
    private final String description;
    private final String usage;
    private final boolean hidden;
    private final CommandTheme theme;
    private final CommandHandler handler;
    private final CommandCompleter completer;
    private final List<SubcommandSpec> subcommands;

    private CommandSpec(Builder builder) {
        this.name = CommandNames.normalize(builder.name);
        this.aliases = CommandNames.aliases(name, builder.aliases.toArray(String[]::new));
        this.permission = blankToNull(builder.permission);
        this.description = builder.description == null ? "" : builder.description;
        this.usage = builder.usage == null ? "" : builder.usage;
        this.hidden = builder.hidden;
        this.theme = builder.theme == null ? CommandTheme.defaults() : builder.theme;
        this.handler = builder.handler;
        this.completer = builder.completer;
        this.subcommands = List.copyOf(builder.subcommands);

        CommandNames.uniqueSiblings(subcommands);
        for (SubcommandSpec child : subcommands) {
            if (child.name().equals(name) || aliases.contains(child.name())) {
                throw new IllegalArgumentException(
                        "subcommand '" + child.name() + "' collides with root command/alias");
            }
            for (String alias : child.aliases()) {
                if (alias.equals(name) || aliases.contains(alias)) {
                    throw new IllegalArgumentException(
                            "subcommand alias '" + alias + "' collides with root command/alias");
                }
            }
        }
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

    /** 根权限；子节点可以覆盖，未写则继承。 */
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

    public CommandTheme theme() {
        return theme;
    }

    /** 根处理器；为 null 时无参数执行会打开根菜单。 */
    public CommandHandler handler() {
        return handler;
    }

    /** 根补全器；用于根节点需要直接接收参数的命令。 */
    public CommandCompleter completer() {
        return completer;
    }

    public List<SubcommandSpec> subcommands() {
        return subcommands;
    }

    /** 按规范名或别名查找直接子命令。 */
    public Optional<SubcommandSpec> subcommand(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.toLowerCase(java.util.Locale.ROOT);
        for (SubcommandSpec child : subcommands) {
            if (child.name().equals(normalized) || child.aliases().contains(normalized)) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 根命令构造器。 */
    public static final class Builder {

        private final String name;
        private final List<String> aliases = new ArrayList<>();
        private final List<SubcommandSpec> subcommands = new ArrayList<>();
        private String permission;
        private String description;
        private String usage;
        private boolean hidden;
        private CommandTheme theme;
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

        public Builder hidden(boolean value) {
            this.hidden = value;
            return this;
        }

        public Builder theme(CommandTheme value) {
            this.theme = value;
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

        public Builder subcommand(SubcommandSpec value) {
            this.subcommands.add(Objects.requireNonNull(value, "subcommand"));
            return this;
        }

        public Builder subcommands(Iterable<SubcommandSpec> values) {
            if (values != null) {
                for (SubcommandSpec value : values) {
                    subcommand(value);
                }
            }
            return this;
        }

        public CommandSpec build() {
            return new CommandSpec(this);
        }
    }
}
