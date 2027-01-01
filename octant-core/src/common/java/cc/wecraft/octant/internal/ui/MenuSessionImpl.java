package cc.wecraft.octant.internal.ui;

import cc.wecraft.octant.api.ui.MenuDefinition;
import cc.wecraft.octant.api.ui.MenuSession;
import org.bukkit.inventory.Inventory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 会话实现；Inventory 只在本包内可见。 */
final class MenuSessionImpl implements MenuSession {

    private final SimpleMenuService service;
    private final UUID playerId;
    private final MenuDefinition menu;
    private final Map<String, String> args;
    private Inventory inventory;
    private boolean closed;

    MenuSessionImpl(
            SimpleMenuService service,
            UUID playerId,
            MenuDefinition menu,
            Map<String, String> args) {
        this.service = Objects.requireNonNull(service, "service");
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.menu = Objects.requireNonNull(menu, "menu");
        this.args = Collections.unmodifiableMap(new LinkedHashMap<>(args == null ? Map.of() : args));
    }

    void inventory(Inventory value) {
        this.inventory = value;
    }

    Inventory inventory() {
        return inventory;
    }

    MenuDefinition menu() {
        return menu;
    }

    boolean closed() {
        return closed;
    }

    void markClosed() {
        this.closed = true;
    }

    @Override
    public UUID playerId() {
        return playerId;
    }

    @Override
    public String menuId() {
        return menu.id();
    }

    @Override
    public Map<String, String> args() {
        return args;
    }

    @Override
    public int page() {
        return menu.page().page();
    }

    @Override
    public void refresh() {
        service.refresh(this);
    }

    @Override
    public void close() {
        service.closeSession(this);
    }
}
