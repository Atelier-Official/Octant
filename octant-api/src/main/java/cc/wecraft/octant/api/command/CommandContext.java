package cc.wecraft.octant.api.command;

import java.util.List;
import java.util.Objects;

/**
 * 一次命令调用的上下文。
 *
 * <p>一个上下文只在当前主线程调用内有效，不要交给异步任务长期持有。参数
 * 列表是不可变副本，处理器内可以安全地再遍历或做下标判断。</p>
 */
public final class CommandContext {

    private final CommandSource source;
    private final CommandService service;
    private final CommandRegistration registration;
    private final String label;
    private final List<String> path;
    private final List<String> args;

    public CommandContext(
            CommandSource source,
            CommandService service,
            CommandRegistration registration,
            String label,
            List<String> path,
            List<String> args
    ) {
        this.source = Objects.requireNonNull(source, "source");
        this.service = Objects.requireNonNull(service, "service");
        this.registration = Objects.requireNonNull(registration, "registration");
        this.label = Objects.requireNonNull(label, "label");
        this.path = List.copyOf(path);
        this.args = List.copyOf(args);
    }

    public CommandSource source() {
        return source;
    }

    public CommandService service() {
        return service;
    }

    public CommandRegistration registration() {
        return registration;
    }

    /** 实际输入的根标签，可能是别名，例如 {@code ztcd}。 */
    public String label() {
        return label;
    }

    /** 已匹配到的子命令规范名路径；根命令为空列表。 */
    public List<String> path() {
        return path;
    }

    /** 剩余参数；包含当前正在补全的最后一个片段。 */
    public List<String> args() {
        return args;
    }

    /** 越界时返回 null，避免调用方每次做边界判断。 */
    public String arg(int index) {
        return index >= 0 && index < args.size() ? args.get(index) : null;
    }

    /** 根命令的菜单主题。 */
    public CommandTheme theme() {
        return registration.spec().theme();
    }

    /** 拼接后的完整命令路径，用于用法提示；不包含参数。 */
    public String commandPath() {
        String base = "/" + label;
        return path.isEmpty() ? base : base + " " + String.join(" ", path);
    }

    /** 发送纯文本；不会解析任何标签。 */
    public void reply(String plain) {
        source.send(CommandText.plain(plain));
    }

    /** 发送可信的 MiniMessage；玩家输入必须先转义。 */
    public void replyMini(String mini) {
        source.send(CommandText.mini(mini));
    }

    /** 发送已构造好的文本。 */
    public void reply(CommandText text) {
        source.send(text);
    }
}
