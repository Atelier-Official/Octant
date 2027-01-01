package cc.wecraft.octant.internal.display;

import cc.wecraft.octant.api.display.DisplayException;
import cc.wecraft.octant.api.display.DisplayHandle;
import cc.wecraft.octant.api.display.DisplayReason;
import cc.wecraft.octant.api.display.DisplayService;
import cc.wecraft.octant.api.display.ItemDisplaySpec;
import cc.wecraft.octant.api.display.TextDisplaySpec;
import cc.wecraft.octant.api.text.TextService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Bukkit 展示实体实现：创建后统一登记，按需过期或整体回收。
 *
 * <p>只使用 Bukkit 的 {@code TextDisplay}/{@code ItemDisplay}，不依赖数据包库；
 * 文本渲染通过 {@link TextService} 动态获取，text 模块关闭时内核的纯文本实现
 * 仍然可用。</p>
 */
public final class SimpleDisplayService implements DisplayService {

    private final JavaPlugin plugin;
    private final int maxActive;
    private final Supplier<TextService> texts;
    private final Map<UUID, Active> displays = new LinkedHashMap<>();
    private boolean closed;

    public SimpleDisplayService(JavaPlugin plugin, int maxActive, Supplier<TextService> texts) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        if (maxActive < 1) {
            throw new IllegalArgumentException("maxActive must be positive");
        }
        this.maxActive = maxActive;
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    @Override
    public DisplayHandle text(TextDisplaySpec spec) {
        requireMainThread();
        requireOpen();
        requireCapacity();
        Objects.requireNonNull(spec, "spec");
        Location location = requireWorld(spec.location());
        location.getChunk().load();
        TextDisplay entity;
        try {
            entity = (TextDisplay) location.getWorld().spawnEntity(location, EntityType.TEXT_DISPLAY);
        } catch (RuntimeException error) {
            throw new DisplayException(DisplayReason.UNSUPPORTED,
                    "text display is not supported on this server", error);
        }
        entity.setText(LegacyComponentSerializer.legacySection().serialize(render(spec)));
        entity.setBillboard(spec.billboard());
        entity.setSeeThrough(spec.seeThrough());
        entity.setShadowed(spec.shadow());
        entity.setViewRange(spec.viewRange());
        entity.setLineWidth(spec.lineWidth());
        entity.setBackgroundColor(Color.fromARGB(spec.backgroundAlpha(), 0, 0, 0));
        return register(entity, spec.durationTicks());
    }

    @Override
    public DisplayHandle item(ItemDisplaySpec spec) {
        requireMainThread();
        requireOpen();
        requireCapacity();
        Objects.requireNonNull(spec, "spec");
        Location location = requireWorld(spec.location());
        location.getChunk().load();
        ItemDisplay entity;
        try {
            entity = (ItemDisplay) location.getWorld().spawnEntity(location, EntityType.ITEM_DISPLAY);
        } catch (RuntimeException error) {
            throw new DisplayException(DisplayReason.UNSUPPORTED,
                    "item display is not supported on this server", error);
        }
        entity.setItemStack(spec.item());
        entity.setBillboard(spec.billboard());
        entity.setViewRange(spec.viewRange());
        entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
        return register(entity, spec.durationTicks());
    }

    @Override
    public Optional<DisplayHandle> find(UUID handleId) {
        if (handleId == null) {
            return Optional.empty();
        }
        synchronized (this) {
            Active active = displays.get(handleId);
            return active == null ? Optional.empty() : Optional.of(active.handle);
        }
    }

    @Override
    public List<DisplayHandle> active() {
        synchronized (this) {
            List<DisplayHandle> handles = new ArrayList<>(displays.size());
            for (Active active : displays.values()) {
                handles.add(active.handle);
            }
            return List.copyOf(handles);
        }
    }

    @Override
    public boolean remove(UUID handleId) {
        requireMainThread();
        Active active;
        synchronized (this) {
            active = handleId == null ? null : displays.remove(handleId);
        }
        if (active == null) {
            return false;
        }
        if (active.expiry != null) {
            active.expiry.cancel();
        }
        active.entity.remove();
        return true;
    }

    @Override
    public int removeAll() {
        requireMainThread();
        List<Active> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(displays.values());
            displays.clear();
        }
        int removed = 0;
        for (Active active : snapshot) {
            if (active.expiry != null) {
                active.expiry.cancel();
            }
            active.entity.remove();
            removed++;
        }
        return removed;
    }

    @Override
    public int size() {
        synchronized (this) {
            return displays.size();
        }
    }

    /** 模块关闭：停过期任务并回收全部实体。 */
    public void shutdown() {
        synchronized (this) {
            closed = true;
        }
        if (!displays.isEmpty()) {
            removeAll();
        }
    }

    private DisplayHandle register(Entity entity, int durationTicks) {
        UUID id = UUID.randomUUID();
        BukkitTask expiry = null;
        if (durationTicks > 0) {
            expiry = Bukkit.getScheduler().runTaskLater(plugin, () -> remove(id), durationTicks);
        }
        Active active = new Active(id, entity, expiry);
        synchronized (this) {
            if (closed) {
                entity.remove();
                throw new DisplayException(DisplayReason.DISABLED, "display module is closed");
            }
            if (displays.size() >= maxActive) {
                entity.remove();
                throw new DisplayException(DisplayReason.CAPACITY_EXCEEDED,
                        "active displays reached " + maxActive);
            }
            displays.put(id, active);
        }
        return active.handle;
    }

    private Component render(TextDisplaySpec spec) {
        TextService service = texts.get();
        if (service == null) {
            return Component.text(spec.text());
        }
        return service.render(spec.text(), Map.of(), spec.context());
    }

    private Location requireWorld(Location location) {
        if (location.getWorld() == null) {
            throw new DisplayException(DisplayReason.WORLD_MISSING, "display location has no world");
        }
        return location;
    }

    private void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new DisplayException(DisplayReason.DISABLED,
                    "display service must run on the Bukkit main thread");
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new DisplayException(DisplayReason.DISABLED, "display module is closed");
        }
    }

    private void requireCapacity() {
        synchronized (this) {
            if (displays.size() >= maxActive) {
                throw new DisplayException(DisplayReason.CAPACITY_EXCEEDED,
                        "active displays reached " + maxActive);
            }
        }
    }

    private final class Handle implements DisplayHandle {

        private final UUID id;
        private final Entity entity;

        private Handle(UUID id, Entity entity) {
            this.id = id;
            this.entity = entity;
        }

        @Override
        public UUID id() {
            return id;
        }

        @Override
        public int entityId() {
            return entity.getEntityId();
        }

        @Override
        public boolean alive() {
            return entity.isValid() && !entity.isDead();
        }

        @Override
        public boolean remove() {
            return SimpleDisplayService.this.remove(id);
        }
    }

    private final class Active {

        private final Entity entity;
        private final BukkitTask expiry;
        private final DisplayHandle handle;

        private Active(UUID id, Entity entity, BukkitTask expiry) {
            this.entity = entity;
            this.expiry = expiry;
            this.handle = new Handle(id, entity);
        }
    }
}
