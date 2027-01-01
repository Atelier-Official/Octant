package cc.wecraft.octant.internal.ui;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.ui.ChatInputResult;
import cc.wecraft.octant.api.ui.ChatInputService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一次性聊天输入：截获下一条聊天消息，超时/退出/取消都有明确结果。
 *
 * <p>只做“取一条纯文本”，不解析表达式，也不把输入广播出去。菜单里的
 * 搜索框、改名框可以复用这个服务。</p>
 */
public final class SimpleChatInputService implements ChatInputService, Listener {

    private final Plugin plugin;
    private final OctantScheduler scheduler;
    private final TextService text;
    private final int timeoutSeconds;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public SimpleChatInputService(
            Plugin plugin,
            OctantScheduler scheduler,
            TextService text,
            int timeoutSeconds) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.text = text;
        this.timeoutSeconds = Math.max(5, timeoutSeconds);
    }

    @Override
    public void request(UUID playerId, String prompt, java.util.function.Consumer<ChatInputResult> callback) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("聊天输入只能在主线程请求");
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            callback.accept(ChatInputResult.offline());
            return;
        }
        Pending previous = pending.remove(playerId);
        if (previous != null) {
            previous.task().cancel();
            previous.callback().accept(ChatInputResult.cancelled());
        }
        player.sendMessage(legacy(text.render(prompt, Map.of(), TextContext.GUI)));
        OctantTask timeout = scheduler.delay(
                timeoutSeconds * 20L,
                () -> complete(playerId, ChatInputResult.timeout()));
        pending.put(playerId, new Pending(callback, timeout));
    }

    @Override
    public boolean cancel(UUID playerId) {
        if (!pending.containsKey(playerId)) {
            return false;
        }
        complete(playerId, ChatInputResult.cancelled());
        return true;
    }

    @Override
    public boolean pending(UUID playerId) {
        return pending.containsKey(playerId);
    }

    @Override
    public void closeAll() {
        for (UUID playerId : new ArrayList<>(pending.keySet())) {
            complete(playerId, ChatInputResult.cancelled());
        }
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        Pending entry = pending.get(event.getPlayer().getUniqueId());
        if (entry == null) {
            return;
        }
        event.setCancelled(true);
        String message = event.getMessage();
        scheduler.sync(() -> complete(event.getPlayer().getUniqueId(),
                ChatInputResult.submitted(message)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        complete(event.getPlayer().getUniqueId(), ChatInputResult.offline());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        complete(event.getEntity().getUniqueId(), ChatInputResult.cancelled());
    }

    private void complete(UUID playerId, ChatInputResult result) {
        if (!Bukkit.isPrimaryThread()) {
            scheduler.sync(() -> complete(playerId, result));
            return;
        }
        Pending entry = pending.remove(playerId);
        if (entry == null) {
            return;
        }
        entry.task().cancel();
        try {
            entry.callback().accept(result);
        } catch (RuntimeException error) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "UI chat input callback failed for " + playerId, error);
        }
    }

    private record Pending(java.util.function.Consumer<ChatInputResult> callback, OctantTask task) {
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacySection().serialize(component);
    }
}
