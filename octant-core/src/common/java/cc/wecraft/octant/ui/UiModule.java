package cc.wecraft.octant.ui;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.ui.ChatInputService;
import cc.wecraft.octant.api.ui.MenuService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.ui.SimpleChatInputService;
import cc.wecraft.octant.internal.ui.SimpleMenuService;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;

import java.util.Set;

/**
 * UI 模块：Bukkit 容器菜单 + 会话 + 点击节流 + 一次性聊天输入。
 *
 * <p>首版只走原版容器，不依赖 PacketEvents；字符矩阵布局由公开
 * {@code MenuBuilder} 解析，模块配置负责后端参数与节流。</p>
 */
public final class UiModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("ui");

    private final OctantApi api;
    private final Plugin plugin;
    private SimpleMenuService menus;
    private SimpleChatInputService chat;

    public UiModule(OctantApi api, Plugin plugin) {
        this.api = api;
        this.plugin = plugin;
    }

    @Override
    public ModuleId id() {
        return ID;
    }

    @Override
    public Set<ModuleId> dependencies() {
        return Set.of(ConfigModule.ID);
    }

    @Override
    public void onEnable() {
        ConfigService config = api.services().require(ConfigService.class);
        config.saveDefault("modules/ui.yml", "modules/ui.yml");
        ConfigFile file = config.load("modules/ui");
        if (file.schemaVersion() != 1) {
            throw new IllegalStateException("modules/ui.yml schema-version must be 1, got "
                    + file.schemaVersion());
        }
        if (!"ui".equals(file.module())) {
            throw new IllegalStateException("modules/ui.yml module must be ui, got " + file.module());
        }

        int clickDelayMs = Math.max(0, file.getInt("click-delay-ms", 100));
        int maxRows = Math.max(1, Math.min(6, file.getInt("max-rows", 6)));
        int chatTimeout = Math.max(5, file.getInt("chat-timeout-seconds", 60));
        String backend = file.getString("backend", "bukkit");
        if (!"bukkit".equalsIgnoreCase(backend)) {
            throw new IllegalStateException("modules/ui.yml backend must be bukkit for P3, got " + backend);
        }
        TextService text = api.services().require(TextService.class);

        menus = new SimpleMenuService(plugin, text, clickDelayMs, maxRows);
        chat = new SimpleChatInputService(plugin, api.scheduler(), text, chatTimeout);
        try {
            api.services().register(MenuService.class, menus);
            api.services().register(ChatInputService.class, chat);
            api.capabilities().publish(Capability.UI, menus);
            plugin.getServer().getPluginManager().registerEvents(menus, plugin);
            plugin.getServer().getPluginManager().registerEvents(chat, plugin);
            api.readiness().complete(ID);
        } catch (RuntimeException error) {
            cleanup();
            throw error;
        }
        plugin.getLogger().info("UI module enabled: click-delay=" + clickDelayMs
                + "ms, max-rows=" + Math.max(1, Math.min(6, maxRows))
                + ", chat-timeout=" + Math.max(5, chatTimeout) + "s");
    }

    @Override
    public void onDisable() {
        cleanup();
    }

    private void cleanup() {
        if (menus != null) {
            menus.closeAll();
            HandlerList.unregisterAll(menus);
            menus = null;
        }
        if (chat != null) {
            chat.closeAll();
            HandlerList.unregisterAll(chat);
            chat = null;
        }
        api.services().unregister(MenuService.class);
        api.services().unregister(ChatInputService.class);
        api.capabilities().revoke(Capability.UI);
    }
}
