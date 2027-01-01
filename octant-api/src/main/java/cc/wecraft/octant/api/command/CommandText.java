package cc.wecraft.octant.api.command;

import java.util.Objects;

/**
 * 命令输出文本的轻量载体。
 *
 * <p>API 模块不依赖 Paper，所以不能直接暴露 Adventure 的 {@code Component}。
 * 这里只保存“文本 + 解析方式”，由核心在发送时转换成服务端的 Component。
 * 三种模式的选择原则：</p>
 *
 * <ul>
 *   <li>{@link Kind#PLAIN}：玩家输入、配置值、物品名等不可信文本，绝不解析标签；</li>
 *   <li>{@link Kind#MINI}：开发者自己写的 MiniMessage，允许渐变、点击、悬停；</li>
 *   <li>{@link Kind#LEGACY}：兼容旧插件的 {@code §} 颜色码，迁移期使用。</li>
 * </ul>
 */
public final class CommandText {

    /** 文本解析方式。 */
    public enum Kind {
        PLAIN,
        MINI,
        LEGACY
    }

    private static final CommandText EMPTY = new CommandText("", Kind.PLAIN);

    private final String value;
    private final Kind kind;

    private CommandText(String value, Kind kind) {
        this.value = value;
        this.kind = kind;
    }

    /** 纯文本：不会解析任何颜色或 MiniMessage 标签。 */
    public static CommandText plain(String value) {
        return new CommandText(Objects.requireNonNull(value, "value"), Kind.PLAIN);
    }

    /** MiniMessage：调用方必须保证内容可信，不要把玩家输入直接拼进来。 */
    public static CommandText mini(String value) {
        return new CommandText(Objects.requireNonNull(value, "value"), Kind.MINI);
    }

    /** 旧式 {@code §} 颜色码，给迁移期插件兜底。 */
    public static CommandText legacy(String value) {
        return new CommandText(Objects.requireNonNull(value, "value"), Kind.LEGACY);
    }

    /** 空文本，避免调用方反复构造。 */
    public static CommandText empty() {
        return EMPTY;
    }

    public String value() {
        return value;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isEmpty() {
        return value.isEmpty();
    }

    @Override
    public String toString() {
        return kind + ":" + value;
    }
}
