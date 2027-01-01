package cc.wecraft.octant.internal.command;

import cc.wecraft.octant.api.command.CommandCompleter;
import cc.wecraft.octant.api.command.CommandContext;
import cc.wecraft.octant.api.command.CommandException;
import cc.wecraft.octant.api.command.CommandHandler;
import cc.wecraft.octant.api.command.CommandRegistration;
import cc.wecraft.octant.api.command.CommandService;
import cc.wecraft.octant.api.command.CommandSource;
import cc.wecraft.octant.api.command.CommandSpec;
import cc.wecraft.octant.api.command.CommandText;
import cc.wecraft.octant.api.command.CommandTheme;
import cc.wecraft.octant.api.command.SubcommandSpec;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 基于 Bukkit CommandMap 的统一命令管理器。
 *
 * <p>为什么不用 Paper 的 Brigadier 注册：Brigadier 在 1.21 与 26 的注册入口、
 * 参数类型和生命周期都有差异，且会把服务端的命令树结构泄漏给下游。这里用
 * 稳定的 {@link CommandMap} 作为入口，命令树、补全、权限和菜单全部由 Octant
 * 自己维护，两条线行为一致。</p>
 *
 * <p>约束：所有公开注册/注销方法都应在主线程调用；命令执行与补全本身也由
 * 服务端主线程触发。管理器不对命令表做并发保护，避免给热路径加锁。</p>
 */
public final class PaperCommandService implements CommandService {

    private final Plugin plugin;
    private final CommandTextRenderer textRenderer;
    private final CommandMenuRenderer menuRenderer;

    /** 规范名 -> 注册。顺序用于诊断输出。 */
    private final Map<String, ManagedRegistration> byName = new LinkedHashMap<>();

    /** 别名 -> 注册；别名与规范名分开存，避免 find 时遍历整棵树。 */
    private final Map<String, ManagedRegistration> byAlias = new LinkedHashMap<>();

    /** owner -> 注册集合；PluginDisableEvent 时按插件批量回收。 */
    private final Map<String, Set<ManagedRegistration>> byOwner = new LinkedHashMap<>();

    private Listener disableListener;
    private boolean started;
    private boolean closed;
    private CommandMap commandMap;

    public PaperCommandService(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.textRenderer = new CommandTextRenderer(plugin);
        this.menuRenderer = new CommandMenuRenderer(textRenderer);
    }

    /**
     * 在插件 onEnable 后调用：注册 PluginDisableEvent 监听，用于自动回收下游命令。
     * 重复调用无副作用，便于模块重载流程容错。
     */
    public void start() {
        if (started || closed) {
            return;
        }
        disableListener = new Listener() {
            @EventHandler
            public void onPluginDisable(PluginDisableEvent event) {
                unregisterOwner(event.getPlugin().getName());
            }
        };
        plugin.getServer().getPluginManager().registerEvents(disableListener, plugin);
        started = true;
    }

    /** 内核关闭：先注销全部命令，再移除监听；幂等。 */
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        unregisterAll();
        if (disableListener != null) {
            HandlerList.unregisterAll(disableListener);
            disableListener = null;
        }
        started = false;
    }

    @Override
    public CommandRegistration register(CommandSpec spec, String owner) {
        Objects.requireNonNull(spec, "spec");
        if (closed) {
            throw new CommandException("command service is closed");
        }
        String normalizedOwner = normalizeOwner(owner);
        ensureAvailable(spec.name());
        for (String alias : spec.aliases()) {
            ensureAvailable(alias);
        }

        ManagedRegistration registration = new ManagedRegistration(this, spec, normalizedOwner);
        CommandMap commandMap = commandMap();
        boolean registered = commandMap.register(normalizedOwner, registration);
        if (!registered) {
            throw new CommandException("command map rejected /" + spec.name()
                    + "; it may already be owned by another plugin");
        }

        byName.put(spec.name(), registration);
        for (String alias : spec.aliases()) {
            byAlias.put(alias, registration);
        }
        byOwner.computeIfAbsent(normalizedOwner, key -> new LinkedHashSet<>()).add(registration);
        return registration;
    }

    @Override
    public Optional<CommandRegistration> find(String nameOrAlias) {
        ManagedRegistration found = lookup(nameOrAlias);
        return Optional.ofNullable(found);
    }

    @Override
    public List<CommandRegistration> registrations() {
        return List.copyOf(byName.values());
    }

    @Override
    public boolean unregister(String nameOrAlias) {
        ManagedRegistration found = lookup(nameOrAlias);
        if (found == null) {
            return false;
        }
        unregisterRegistration(found);
        return true;
    }

    @Override
    public void unregisterOwner(String owner) {
        String normalizedOwner = normalizeOwner(owner);
        Set<ManagedRegistration> owned = byOwner.get(normalizedOwner);
        if (owned == null || owned.isEmpty()) {
            return;
        }
        // 复制一份再注销，避免 unregisterRegistration 修改 byOwner 时触发
        // ConcurrentModificationException。
        for (ManagedRegistration registration : new ArrayList<>(owned)) {
            unregisterRegistration(registration);
        }
    }

    @Override
    public void unregisterAll() {
        for (ManagedRegistration registration : new ArrayList<>(byName.values())) {
            unregisterRegistration(registration);
        }
        byName.clear();
        byAlias.clear();
        byOwner.clear();
    }

    @Override
    public boolean openMenu(CommandSource source, String rootNameOrAlias, int page) {
        Objects.requireNonNull(source, "source");
        ManagedRegistration registration = lookup(rootNameOrAlias);
        if (registration == null) {
            sendError(source, CommandTheme.defaults().error(), "命令不存在: " + rootNameOrAlias);
            return false;
        }
        if (!allowed(source, registration.spec.permission())) {
            sendPermissionError(source, registration.spec, registration.spec.name(), List.of());
            return false;
        }
        menuRenderer.render(source, registration.spec, null, List.of(), registration.spec.name(), page);
        return true;
    }

    // ---------------------------------------------------------------------
    // 命令执行
    // ---------------------------------------------------------------------

    private void dispatch(ManagedRegistration registration, CommandSender sender, String label, String[] rawArgs) {
        CommandSource source = new PaperCommandSource(sender, textRenderer);
        List<String> args = rawArgs == null
                ? List.of()
                : Arrays.stream(rawArgs).filter(Objects::nonNull).toList();
        try {
            route(registration, source, label, args);
        } catch (CommandException error) {
            // 预期错误只展示消息，不把堆栈发给执行者。
            sendError(source, registration.spec.theme().error(), error.getMessage());
        } catch (RuntimeException error) {
            plugin.getLogger().warning("Command /" + label + " failed: " + error);
            sendError(source, registration.spec.theme().error(), "命令执行失败，请查看控制台日志。");
        }
    }

    private void route(ManagedRegistration registration, CommandSource source,
                       String label, List<String> args) {
        CommandSpec root = registration.spec;
        if (!allowed(source, root.permission())) {
            sendPermissionError(source, root, label, List.of());
            return;
        }

        SubcommandSpec node = null;
        List<String> path = new ArrayList<>();
        List<SubcommandSpec> children = root.subcommands();
        String requiredPermission = root.permission();
        int index = 0;

        while (index < args.size()) {
            String token = args.get(index);
            if (isHelpToken(token) && !hasExplicitHelp(children)) {
                int page = parsePage(source, root, label, path, args, index + 1);
                if (page != Integer.MIN_VALUE) {
                    menuRenderer.render(source, root, node, path, label, page);
                }
                return;
            }
            SubcommandSpec child = findChild(children, token);
            if (child == null) {
                break;
            }
            node = child;
            path.add(child.name());
            index++;
            if (child.permission() != null) {
                requiredPermission = child.permission();
            }
            children = child.children();
        }

        if (!allowed(source, requiredPermission)) {
            sendPermissionError(source, root, label, path);
            return;
        }

        if (node == null) {
            if (index == args.size()) {
                if (root.handler() != null) {
                    execute(registration, source, label, path, List.of());
                } else {
                    menuRenderer.render(source, root, null, path, label, 1);
                }
            } else {
                unknown(source, root, label, path, children, args.get(index));
            }
            return;
        }

        if (index == args.size()) {
            if (node.handler() != null) {
                execute(registration, source, label, path, List.of());
            } else if (!node.children().isEmpty()) {
                menuRenderer.render(source, root, node, path, label, 1);
            } else {
                sendError(source, root.theme().error(), "该命令没有配置执行器。");
            }
            return;
        }

        if (!children.isEmpty()) {
            unknown(source, root, label, path, children, args.get(index));
        } else if (node.handler() != null) {
            execute(registration, source, label, path, args.subList(index, args.size()));
        } else {
            sendError(source, root.theme().error(), "该命令不接受参数。");
        }
    }

    private void execute(ManagedRegistration registration, CommandSource source, String label,
                         List<String> path, List<String> tailArgs) {
        CommandHandler handler = registration.spec.handler();
        SubcommandSpec node = path.isEmpty() ? null : lastNode(registration.spec, path);
        if (node != null) {
            handler = node.handler();
        }
        if (handler == null) {
            // 理论上 route 已经拦截；这里兜底，避免空指针。
            sendError(source, registration.spec.theme().error(), "该命令没有配置执行器。");
            return;
        }
        CommandContext context = new CommandContext(
                source, this, registration, label, path, tailArgs);
        handler.execute(context);
    }

    /**
     * 按规范路径找到末尾节点；路径来自 route 的规范名，不会包含别名。
     */
    private SubcommandSpec lastNode(CommandSpec root, List<String> path) {
        SubcommandSpec current = null;
        List<SubcommandSpec> level = root.subcommands();
        for (String token : path) {
            SubcommandSpec found = findChild(level, token);
            if (found == null) {
                return null;
            }
            current = found;
            level = found.children();
        }
        return current;
    }

    private int parsePage(CommandSource source, CommandSpec root, String label,
                          List<String> path, List<String> args, int pageIndex) {
        if (pageIndex >= args.size()) {
            return 1;
        }
        if (pageIndex + 1 < args.size()) {
            sendError(source, root.theme().error(), "用法: " + commandPath(label, path) + " help [页码]");
            return Integer.MIN_VALUE;
        }
        try {
            return Integer.parseInt(args.get(pageIndex));
        } catch (NumberFormatException error) {
            sendError(source, root.theme().error(), "页码必须是数字。");
            return Integer.MIN_VALUE;
        }
    }

    private void unknown(CommandSource source, CommandSpec root, String label,
                         List<String> path, List<SubcommandSpec> children, String token) {
        List<String> suggestions = suggestions(source, children, token);
        StringBuilder message = new StringBuilder();
        message.append("未知子命令: ").append(textRenderer.escape(token));
        if (!suggestions.isEmpty()) {
            message.append("；你是不是想输入 ");
            for (int i = 0; i < suggestions.size(); i++) {
                if (i > 0) {
                    message.append(" / ");
                }
                message.append(textRenderer.escape(suggestions.get(i)));
            }
        }
        message.append("。使用 ").append(textRenderer.escape(commandPath(label, path)))
                .append(" help 查看命令菜单。");
        sendError(source, root.theme().error(), message.toString());
    }

    private List<String> suggestions(CommandSource source, List<SubcommandSpec> children, String token) {
        String normalized = token == null ? "" : token.toLowerCase(Locale.ROOT);
        List<Suggestion> scored = new ArrayList<>();
        for (SubcommandSpec child : children) {
            if (child.hidden() || !allowed(source, child.permission())) {
                continue;
            }
            int distance = distance(normalized, child.name());
            if (distance <= 3) {
                scored.add(new Suggestion(child.name(), distance));
            }
        }
        scored.sort((left, right) -> {
            int byDistance = Integer.compare(left.distance, right.distance);
            return byDistance != 0 ? byDistance : left.name.compareTo(right.name);
        });
        List<String> result = new ArrayList<>();
        for (Suggestion suggestion : scored) {
            if (result.size() >= 3) {
                break;
            }
            result.add(suggestion.name);
        }
        return result;
    }

    // ---------------------------------------------------------------------
    // Tab 补全
    // ---------------------------------------------------------------------

    private List<String> complete(ManagedRegistration registration, CommandSender sender,
                                  String alias, String[] rawArgs) {
        CommandSource source = new PaperCommandSource(sender, textRenderer);
        if (!allowed(source, registration.spec.permission())) {
            return List.of();
        }
        List<String> args = rawArgs == null
                ? List.of()
                : Arrays.stream(rawArgs).filter(Objects::nonNull).toList();

        List<SubcommandSpec> children = registration.spec.subcommands();
        List<String> path = new ArrayList<>();
        SubcommandSpec node = null;
        int index = 0;

        // 除最后一个正在输入的片段外，前面的 token 都必须是已匹配的节点。
        while (index < args.size() - 1) {
            SubcommandSpec child = findChild(children, args.get(index));
            if (child == null) {
                return List.of();
            }
            node = child;
            path.add(child.name());
            index++;
            children = child.children();
        }

        String prefix = args.isEmpty() ? "" : args.get(args.size() - 1);
        LinkedHashSet<String> candidates = new LinkedHashSet<>();

        // 当前层可用的子命令名与别名。
        for (SubcommandSpec child : children) {
            if (child.hidden() || !allowed(source, child.permission())) {
                continue;
            }
            addIfPrefix(candidates, child.name(), prefix);
            for (String childAlias : child.aliases()) {
                addIfPrefix(candidates, childAlias, prefix);
            }
        }

        // 没有显式 help 子命令时，管理器提供隐式 help。
        if (!hasExplicitHelp(children)) {
            addIfPrefix(candidates, "help", prefix);
        }

        // 叶子节点或“既可分组又可执行”的节点，追加业务补全。
        CommandCompleter completer = null;
        List<String> completerArgs = List.of();
        if (node == null && registration.spec.handler() != null) {
            completer = registration.spec.completer();
            completerArgs = args;
        } else if (node != null && node.handler() != null) {
            completer = node.completer();
            completerArgs = args.subList(index, args.size());
        }

        if (completer != null) {
            try {
                CommandContext context = new CommandContext(
                        source, this, registration, alias, path, completerArgs);
                List<String> supplied = completer.complete(context, prefix);
                if (supplied != null) {
                    for (String value : supplied) {
                        if (value != null && !value.isBlank()) {
                            addIfPrefix(candidates, value, prefix);
                        }
                    }
                }
            } catch (RuntimeException error) {
                // 补全失败不能影响玩家继续输入，只记录日志。
                plugin.getLogger().warning("Command completion failed for /" + alias + ": " + error);
            }
        }

        return List.copyOf(candidates);
    }

    private void addIfPrefix(Collection<String> target, String value, String prefix) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (prefix == null || prefix.isBlank()
                || value.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
            target.add(value);
        }
    }

    // ---------------------------------------------------------------------
    // 注册与注销
    // ---------------------------------------------------------------------

    private void ensureAvailable(String label) {
        if (commandMap().getCommand(label) != null) {
            throw new CommandException("command label already in use: " + label);
        }
    }

    /**
     * 解析服务端的 CommandMap。
     *
     * <p>{@code Server#getCommandMap()} 是 Paper 的便捷方法，Spigot 的
     * {@code Server} 接口没有它。两者的 CraftServer 实现都有同名方法，
     * 因此用反射取一次并缓存；命令管理器本身仍走 Bukkit CommandMap。</p>
     */
    private CommandMap commandMap() {
        CommandMap cached = commandMap;
        if (cached != null) {
            return cached;
        }
        try {
            Object server = plugin.getServer();
            Object value = server.getClass().getMethod("getCommandMap").invoke(server);
            if (value instanceof CommandMap map) {
                commandMap = map;
                return map;
            }
            throw new CommandException("server CommandMap is not a Bukkit CommandMap: " + value);
        } catch (ReflectiveOperationException error) {
            Throwable cause = error.getCause();
            throw new CommandException("cannot access server CommandMap: "
                    + (cause == null ? error.getMessage() : cause.getMessage()), error);
        }
    }

    private ManagedRegistration lookup(String nameOrAlias) {
        if (nameOrAlias == null || nameOrAlias.isBlank()) {
            return null;
        }
        String key = nameOrAlias.trim().toLowerCase(Locale.ROOT);
        ManagedRegistration registration = byName.get(key);
        return registration != null ? registration : byAlias.get(key);
    }

    private void unregisterRegistration(ManagedRegistration registration) {
        if (!registration.active) {
            return;
        }
        registration.active = false;
        registration.unregister(commandMap());

        byName.remove(registration.spec.name());
        for (String alias : registration.spec.aliases()) {
            byAlias.remove(alias);
        }
        Set<ManagedRegistration> owned = byOwner.get(registration.owner);
        if (owned != null) {
            owned.remove(registration);
            if (owned.isEmpty()) {
                byOwner.remove(registration.owner);
            }
        }
    }

    private static String normalizeOwner(String owner) {
        return owner == null || owner.isBlank() ? "anonymous" : owner.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean allowed(CommandSource source, String permission) {
        return source.hasPermission(permission) || source.isOp();
    }

    private void sendError(CommandSource source, String color, String message) {
        // 不关闭颜色标签，直接用 <gray> 覆盖；十六进制颜色的闭合标签在
        // 不同 MiniMessage 版本里写法不完全一致，覆盖更稳。
        source.send(CommandText.mini("<" + color + ">✖ <gray>"
                + textRenderer.escape(message) + "</gray>"));
    }

    private void sendPermissionError(CommandSource source, CommandSpec root,
                                     String label, List<String> path) {
        sendError(source, root.theme().error(),
                "你没有权限执行 " + commandPath(label, path) + "。");
    }

    private static String commandPath(String label, List<String> path) {
        String base = "/" + label;
        return path.isEmpty() ? base : base + " " + String.join(" ", path);
    }

    private static boolean isHelpToken(String token) {
        return "help".equalsIgnoreCase(token) || "?".equals(token);
    }

    private static boolean hasExplicitHelp(List<SubcommandSpec> children) {
        return findChild(children, "help") != null;
    }

    private static SubcommandSpec findChild(List<SubcommandSpec> children, String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String normalized = token.toLowerCase(Locale.ROOT);
        for (SubcommandSpec child : children) {
            if (child.name().equals(normalized) || child.aliases().contains(normalized)) {
                return child;
            }
        }
        return null;
    }

    /**
     * Levenshtein 距离，只用于“你是不是想输入”的轻量提示。限制在短命令名上，
     * 不做编辑距离矩阵的额外优化。
     */
    private static int distance(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }

    /** 记录一次注册；既是 Bukkit Command，也是 API 句柄。 */
    private final class ManagedRegistration extends Command implements CommandRegistration {

        private final PaperCommandService service;
        private final CommandSpec spec;
        private final String owner;
        private boolean active = true;

        private ManagedRegistration(PaperCommandService service, CommandSpec spec, String owner) {
            super(spec.name(), spec.description(), "/" + spec.name() + " help",
                    new ArrayList<>(spec.aliases()));
            this.service = service;
            this.spec = spec;
            this.owner = owner;
        }

        @Override
        public boolean execute(CommandSender sender, String commandLabel, String[] args) {
            service.dispatch(this, sender, commandLabel, args);
            return true;
        }

        @Override
        public List<String> tabComplete(CommandSender sender, String alias, String[] args)
                throws IllegalArgumentException {
            return service.complete(this, sender, alias, args);
        }

        @Override
        public CommandSpec spec() {
            return spec;
        }

        @Override
        public String owner() {
            return owner;
        }

        @Override
        public boolean active() {
            return active;
        }

        @Override
        public void unregister() {
            service.unregisterRegistration(this);
        }
    }

    private record Suggestion(String name, int distance) {
    }
}
