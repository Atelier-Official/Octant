package cc.wecraft.octant.internal.command;

import cc.wecraft.octant.api.command.CommandText;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.plugin.Plugin;

/**
 * 把 API 的 {@link CommandText} 转成 Adventure Component。
 *
 * <p>MiniMessage 解析失败时退回纯文本并写一次警告，而不是把异常抛给命令
 * 执行者：命令输出不应该因为一个写错的渐变标签导致整个命令失败。</p>
 */
final class CommandTextRenderer {

    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final Plugin plugin;

    CommandTextRenderer(Plugin plugin) {
        this.plugin = plugin;
    }

    Component render(CommandText text) {
        return switch (text.kind()) {
            case PLAIN -> Component.text(text.value());
            case LEGACY -> LegacyComponentSerializer.legacySection().deserialize(text.value());
            case MINI -> renderMini(text.value());
        };
    }

    String renderLegacy(CommandText text) {
        return LegacyComponentSerializer.legacySection().serialize(render(text));
    }

    private Component renderMini(String value) {
        try {
            return MINI.deserialize(value);
        } catch (RuntimeException error) {
            plugin.getLogger().warning("Invalid MiniMessage in command output: " + error.getMessage());
            return Component.text(value);
        }
    }

    /**
     * 把不可信文本转成 MiniMessage 安全文本。
     *
     * <p>只处理两个转义符：反斜杠本身与左尖括号。玩家名、物品名里即使出现
     * {@code <red>} 也只会原样显示，不会变成颜色标签。</p>
     */
    String escape(String value) {
        return value.replace("\\", "\\\\").replace("<", "\\<");
    }
}
