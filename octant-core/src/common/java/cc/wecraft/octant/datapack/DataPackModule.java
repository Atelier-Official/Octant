package cc.wecraft.octant.datapack;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.datapack.DataPackService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.datapack.SimpleDataPackService;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.Set;

/**
 * datapack 模块：把下游生成的数据包安装到 Octant 暂存目录，再复制到世界 datapacks。
 *
 * <p>默认只做静态安装，不调用 runtime reload；配置 {@code apply-mode: reload}
 * 时才启用运行期 {@code refreshPacks + setEnabled + reloadData}。后者是全局
 * reload，必须由服务端主线程调用。</p>
 */
public final class DataPackModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("datapack");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleDataPackService service;
    private ConfigFile config;
    private Listener serverLoadListener;

    public DataPackModule(OctantApi api, JavaPlugin plugin) {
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
        configService.saveDefault("modules/datapack.yml", "modules/datapack.yml");
        config = configService.load("modules/datapack");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/datapack.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"datapack".equals(config.module())) {
            throw new IllegalStateException("modules/datapack.yml module must be datapack, got "
                    + config.module());
        }

        Path staging = plugin.getDataFolder().toPath()
                .resolve(config.getString("staging-directory", "datapacks"));
        String worldName = config.getString("world", "world");
        World world = plugin.getServer().getWorld(worldName);
        if (world == null && !plugin.getServer().getWorlds().isEmpty()) {
            world = plugin.getServer().getWorlds().get(0);
            plugin.getLogger().warning("datapack world=" + worldName
                    + " not found; using " + world.getName());
        }
        if (world == null) {
            throw new IllegalStateException("datapack module requires at least one loaded world");
        }
        Path worldDatapacks = plugin.getServer().getWorldContainer().toPath()
                .resolve(world.getName())
                .resolve("datapacks");
        String applyMode = config.getString("apply-mode", "restart");
        boolean runtimeReload = false;
        if ("reload".equalsIgnoreCase(applyMode)) {
            runtimeReload = true;
            plugin.getLogger().info("Datapack apply-mode: reload (opt-in, global reloadData)");
        } else if (!"restart".equalsIgnoreCase(applyMode)) {
            plugin.getLogger().warning("datapack apply-mode=" + applyMode
                    + " is invalid; expected restart or reload; using restart");
        }

        service = new SimpleDataPackService(
                plugin,
                staging,
                worldDatapacks,
                config.getBoolean("install-to-world", true),
                config.getInt("limits.max-files", 8192),
                config.getLong("limits.max-bytes", 16L * 1024L * 1024L),
                runtimeReload
        );

        api.services().register(DataPackService.class, service);
        api.capabilities().publish(Capability.DATAPACK, service);
        // Spigot 启动早期命令表可能还没就绪；ServerLoadEvent 后再补一次启用。
        serverLoadListener = new Listener() {
            @EventHandler
            public void onServerLoad(ServerLoadEvent event) {
                if (service != null) {
                    service.enableInstalled();
                }
            }
        };
        plugin.getServer().getPluginManager().registerEvents(serverLoadListener, plugin);
        service.enableInstalled();
        api.readiness().complete(ID);
        plugin.getLogger().info("Datapack staging: " + staging + ", world target: "
                + worldDatapacks + " (world=" + world.getName() + ")");
    }

    @Override
    public void onDisable() {
        if (serverLoadListener != null) {
            HandlerList.unregisterAll(serverLoadListener);
            serverLoadListener = null;
        }
        api.capabilities().revoke(Capability.DATAPACK);
        api.services().unregister(DataPackService.class);
        service = null;
        config = null;
    }
}
