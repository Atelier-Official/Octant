package cc.wecraft.octant.item;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.item.ItemService;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.item.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;

/**
 * item 模块：装配原版、PDC 与各厂商物品源。
 *
 * <p>provider 采用反射适配，不把 8 家物品插件做成编译依赖。模块在
 * {@link ServerLoadEvent} 再扫描一次，解决 Paper 插件与普通插件启用顺序不同
 * 导致的“先启动 Octant、后启动物品插件”问题。</p>
 */
public final class ItemModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("item");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleItemService service;
    private ConfigFile config;

    public ItemModule(OctantApi api, JavaPlugin plugin) {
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
        ConfigService configService = api.services().require(ConfigService.class);
        configService.saveDefault("modules/item.yml", "modules/item.yml");
        config = configService.load("modules/item");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/item.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"item".equals(config.module())) {
            throw new IllegalStateException("modules/item.yml module must be item, got " + config.module());
        }

        service = new SimpleItemService(plugin.getLogger());
        discoverProviders();
        api.services().register(ItemService.class, service);
        api.capabilities().publish(Capability.ITEM, service);
        if (hasExternalSource()) {
            api.capabilities().publish(Capability.BRIDGE_ITEM, service);
        }

        // Paper 插件可能先于普通插件启用；ServerLoadEvent 时所有插件已就绪。
        plugin.getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onServerLoad(ServerLoadEvent event) {
                discoverProviders();
                if (hasExternalSource()) {
                    api.capabilities().publish(Capability.BRIDGE_ITEM, service);
                }
                logSources("server-load");
            }
        }, plugin);

        logSources("enable");
        api.readiness().complete(ID);
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.BRIDGE_ITEM);
        api.capabilities().revoke(Capability.ITEM);
        api.services().unregister(ItemService.class);
        service = null;
        config = null;
    }

    private void discoverProviders() {
        if (service == null) {
            return;
        }
        if (enabled("vanilla") && !service.hasKind(ItemSourceKind.VANILLA)) {
            service.register(new VanillaItemSource());
        }
        if (enabled("custom") && !service.hasKind(ItemSourceKind.CUSTOM)) {
            service.register(new PdcItemSource());
        }
        add("MMOItems", ItemSourceKind.MMOITEMS, "mmoitems", () -> new MmoItemsSource(requirePlugin("MMOItems")));
        add("NeigeItems", ItemSourceKind.NEIGEITEMS, "neigeitems",
                () -> new NeigeItemsSource(requirePlugin("NeigeItems")));
        add("Nexo", ItemSourceKind.NEXO, "nexo", () -> new NexoSource(requirePlugin("Nexo")));
        add("Oraxen", ItemSourceKind.ORAXEN, "oraxen", () -> new OraxenSource(requirePlugin("Oraxen")));
        add("ItemsAdder", ItemSourceKind.ITEMSADDER, "itemsadder",
                () -> new ItemsAdderSource(requirePlugin("ItemsAdder")));
        add("CraftEngine", ItemSourceKind.CRAFTENGINE, "craftengine",
                () -> new CraftEngineSource(requirePlugin("CraftEngine")));
        add("RPGItems", ItemSourceKind.RPGITEMS, "rpgitems", () -> new RpgItemsSource(requirePlugin("RPGItems")));
        add("SX-Item", ItemSourceKind.SXITEM, "sxitem", () -> new SxItemSource(requirePlugin("SX-Item")));
    }

    private void add(String pluginName, ItemSourceKind kind, String configKey,
                     ProviderFactory factory) {
        if (!enabled(configKey) || service.hasKind(kind)) {
            return;
        }
        Plugin owner = plugin.getServer().getPluginManager().getPlugin(pluginName);
        if (owner == null || !owner.isEnabled()) {
            return;
        }
        try {
            service.register(factory.create());
        } catch (ReflectiveOperationException | RuntimeException error) {
            plugin.getLogger().warning("Item source " + pluginName + " unavailable: " + error);
        }
    }

    private Plugin requirePlugin(String name) {
        Plugin owner = plugin.getServer().getPluginManager().getPlugin(name);
        if (owner == null) {
            throw new IllegalStateException("plugin not loaded: " + name);
        }
        return owner;
    }

    private boolean enabled(String key) {
        return config != null && config.getBoolean("sources." + key, true);
    }

    private boolean hasExternalSource() {
        if (service == null) {
            return false;
        }
        for (ItemSourceKind kind : service.sources()) {
            if (kind != ItemSourceKind.VANILLA && kind != ItemSourceKind.CUSTOM) {
                return true;
            }
        }
        return false;
    }

    private void logSources(String phase) {
        if (service == null) {
            return;
        }
        plugin.getLogger().info("Item sources (" + phase + "): " + service.sources()
                + ", providers=" + service.providers().size());
    }

    /** 反射 provider 构造器可以抛受检异常，不能直接用 Supplier。 */
    @FunctionalInterface
    private interface ProviderFactory {
        ItemSourceProvider create() throws ReflectiveOperationException;
    }
}
