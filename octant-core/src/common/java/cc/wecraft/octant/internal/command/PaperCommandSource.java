package cc.wecraft.octant.internal.command;

import cc.wecraft.octant.api.command.CommandSource;
import cc.wecraft.octant.api.command.CommandText;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Objects;
import java.util.UUID;

/**
 * Bukkit CommandSender 到 API {@link CommandSource} 的适配器。
 *
 * <p>每次命令/补全调用都新建一个轻量包装，不缓存 sender，避免玩家退出后
 * 留下强引用。原生对象只在当前调用栈内暴露。</p>
 */
final class PaperCommandSource implements CommandSource {

    private final CommandSender sender;
    private final CommandTextRenderer renderer;

    PaperCommandSource(CommandSender sender, CommandTextRenderer renderer) {
        this.sender = Objects.requireNonNull(sender, "sender");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
    }

    @Override
    public String name() {
        return sender.getName();
    }

    @Override
    public boolean isPlayer() {
        return sender instanceof Player;
    }

    @Override
    public UUID uniqueId() {
        return sender instanceof Player player ? player.getUniqueId() : null;
    }

    @Override
    public boolean hasPermission(String permission) {
        return permission == null || permission.isBlank() || sender.hasPermission(permission);
    }

    @Override
    public boolean isOp() {
        return sender.isOp();
    }

    @Override
    public void send(CommandText text) {
        // 空文本不发送，避免产生空行刷屏。
        if (text == null || text.isEmpty()) {
            return;
        }
        sender.sendMessage(renderer.renderLegacy(text));
    }

    @Override
    public Object nativeSource() {
        return sender;
    }
}
