package cc.wecraft.octant.internal.ui;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.ui.MenuClick;
import cc.wecraft.octant.api.ui.MenuDefinition;
import cc.wecraft.octant.api.ui.MenuException;
import cc.wecraft.octant.api.ui.MenuIcon;
import cc.wecraft.octant.api.ui.MenuService;
import cc.wecraft.octant.api.ui.MenuSession;
import cc.wecraft.octant.api.ui.MenuSlot;
import cc.wecraft.octant.api.util.Keys;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Paper 容器后端：字符布局菜单、会话、点击节流与生命周期清理。
 *
 * <p>借鉴 Emaki 的 GuiSession 形态和 YeeCore 的字符矩阵配置，但渲染只走
 * Bukkit Inventory：打开时一次性铺格子，数据变化时 {@link #refresh(UUID)}
 * 重绘，不做每 tick 刷新。</p>
 */
public final class SimpleMenuService implements MenuService, Listener {

    private final Plugin plugin;
    private final TextService text;
    private final int clickDelayMs;
    private final int maxRows;
    private final Map<UUID, MenuSessionImpl> sessions = new LinkedHashMap<>();
    private final Map<UUID, Long> lastClick = new LinkedHashMap<>();
    /** 同一 item_model 渲染失败只告警一次，避免每次刷新刷屏。 */
    private final Set<String> itemModelWarnings = new HashSet<>();

    public SimpleMenuService(Plugin plugin, TextService text, int clickDelayMs, int maxRows) {
        this.plugin = plugin;
        this.text = text;
        this.clickDelayMs = Math.max(0, clickDelayMs);
        this.maxRows = Math.max(1, Math.min(6, maxRows));
    }

    @Override
    public MenuSession open(UUID playerId, MenuDefinition menu, Map<String, String> args) {
        if (!Bukkit.isPrimaryThread()) {
            throw new MenuException("菜单只能在主线程打开");
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            throw new MenuException("玩家不在线: " + playerId);
        }
        if (menu.rows() > maxRows) {
            throw new MenuException("菜单行数 " + menu.rows() + " 超过上限 " + maxRows);
        }
        MenuSessionImpl existing = sessions.remove(playerId);
        if (existing != null) {
            closeInventory(player, existing);
        }

        MenuSessionImpl session = new MenuSessionImpl(this, playerId, menu, args);
        MenuHolder holder = new MenuHolder(session);
        Component title = text.render(menu.title(), session.args(), TextContext.GUI);
        String legacyTitle = LegacyComponentSerializer.legacySection().serialize(title);
        Inventory inventory = Bukkit.createInventory(holder, menu.size(), legacyTitle);
        session.inventory(inventory);
        render(session);
        sessions.put(playerId, session);
        player.openInventory(inventory);
        return session;
    }

    @Override
    public Optional<MenuSession> session(UUID playerId) {
        return Optional.ofNullable(sessions.get(playerId));
    }

    @Override
    public boolean close(UUID playerId) {
        MenuSessionImpl session = sessions.get(playerId);
        if (session == null) {
            return false;
        }
        closeSession(session);
        return true;
    }

    @Override
    public boolean refresh(UUID playerId) {
        MenuSessionImpl session = sessions.get(playerId);
        if (session == null || session.closed()) {
            return false;
        }
        render(session);
        return true;
    }

    @Override
    public void closeAll() {
        for (MenuSessionImpl session : new ArrayList<>(sessions.values())) {
            closeSession(session);
        }
        sessions.clear();
        lastClick.clear();
    }

    void refresh(MenuSessionImpl session) {
        if (!session.closed()) {
            render(session);
        }
    }

    void closeSession(MenuSessionImpl session) {
        if (session.closed()) {
            return;
        }
        sessions.remove(session.playerId(), session);
        session.markClosed();
        Player player = Bukkit.getPlayer(session.playerId());
        if (player != null) {
            closeInventory(player, session);
        }
    }

    private void closeInventory(Player player, MenuSessionImpl session) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof MenuHolder holder
                && holder.session() == session) {
            player.closeInventory();
        }
    }

    private void render(MenuSessionImpl session) {
        Inventory inventory = session.inventory();
        if (inventory == null) {
            return;
        }
        inventory.clear();
        for (MenuSlot slot : session.menu().slots()) {
            if (slot.index() >= inventory.getSize()) {
                continue;
            }
            inventory.setItem(slot.index(), item(slot.icon(), session.args()));
        }
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacySection().serialize(component);
    }

    @SuppressWarnings("deprecation")
    private ItemStack item(MenuIcon icon, Map<String, String> args) {
        Material material = Material.matchMaterial(icon.material());
        if (material == null) {
            plugin.getLogger().warning("UI menu material not found: " + icon.material());
            material = Material.STONE;
        }
        ItemStack stack = new ItemStack(material, icon.amount());
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (!icon.name().isBlank()) {
                meta.setDisplayName(legacy(text.render(icon.name(), args, TextContext.GUI)));
            }
            if (!icon.lore().isEmpty()) {
                List<String> lore = new ArrayList<>();
                for (String line : icon.lore()) {
                    lore.add(legacy(text.render(line, args, TextContext.GUI)));
                }
                meta.setLore(lore);
            }
            if (icon.glow()) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (!icon.itemModel().isBlank()) {
                applyItemModel(meta, icon.itemModel());
            }
            if (icon.customModelData() > 0) {
                meta.setCustomModelData(icon.customModelData());
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private void applyItemModel(ItemMeta meta, String raw) {
        NamespacedKey key = parseModelKey(raw);
        if (key == null) {
            warnItemModel(raw, "UI menu item_model ignored (expected <namespace>:<path>): " + raw);
            return;
        }
        try {
            meta.setItemModel(key);
        } catch (LinkageError | RuntimeException error) {
            warnItemModel(raw, "UI menu item_model ignored on this server (" + error.getClass().getSimpleName()
                    + "): " + raw);
        }
    }

    private static NamespacedKey parseModelKey(String raw) {
        // NamespacedKey.fromString 会把缺少冒号的文本当作 minecraft 命名空间；菜单模型要求显式 <namespace>:<path>。
        int colon = raw.indexOf(':');
        if (colon <= 0 || colon != raw.lastIndexOf(':') || colon >= raw.length() - 1) {
            return null;
        }
        return Keys.parse(raw).orElse(null);
    }

    private void warnItemModel(String raw, String message) {
        if (itemModelWarnings.add(raw)) {
            plugin.getLogger().warning(message);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) {
            return;
        }
        MenuSessionImpl session = holder.session();
        if (session.closed()) {
            return;
        }
        // 整个容器事件都取消：菜单物品不允许被拿走，玩家背包点击也不透传。
        event.setCancelled(true);
        if (event.getClickedInventory() == null) {
            if (session.menu().closeOnOutsideClick()) {
                session.close();
            }
            return;
        }
        if (!event.getClickedInventory().equals(event.getView().getTopInventory())) {
            // 玩家背包属于同一个视图，只是下半部分；只拦截，不关闭菜单。
            return;
        }
        int slotIndex = event.getRawSlot();
        if (slotIndex < 0 || slotIndex >= session.menu().size()) {
            return;
        }
        if (throttled(session.playerId())) {
            return;
        }
        Optional<MenuSlot> slot = session.menu().slot(slotIndex);
        if (slot.isEmpty() || slot.get().action() == null) {
            return;
        }
        try {
            slot.get().action().onClick(session, click(event.getClick()));
        } catch (RuntimeException error) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "UI menu click failed: " + session.menuId() + " slot=" + slotIndex, error);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder holder) {
            MenuSessionImpl session = holder.session();
            sessions.remove(session.playerId(), session);
            session.markClosed();
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        close(event.getPlayer().getUniqueId());
        lastClick.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        close(event.getEntity().getUniqueId());
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        close(event.getPlayer().getUniqueId());
    }

    private boolean throttled(UUID playerId) {
        if (clickDelayMs <= 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long previous = lastClick.put(playerId, now);
        return previous != null && now - previous < clickDelayMs;
    }

    private static MenuClick click(ClickType type) {
        return switch (type) {
            case LEFT -> MenuClick.LEFT;
            case RIGHT -> MenuClick.RIGHT;
            case SHIFT_LEFT -> MenuClick.SHIFT_LEFT;
            case SHIFT_RIGHT -> MenuClick.SHIFT_RIGHT;
            default -> MenuClick.OTHER;
        };
    }

    private static final class MenuHolder implements InventoryHolder {

        private final MenuSessionImpl session;

        private MenuHolder(MenuSessionImpl session) {
            this.session = session;
        }

        MenuSessionImpl session() {
            return session;
        }

        @Override
        public Inventory getInventory() {
            return session.inventory();
        }
    }
}
