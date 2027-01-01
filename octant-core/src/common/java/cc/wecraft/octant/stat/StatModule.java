package cc.wecraft.octant.stat;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.stat.StatService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.data.DataModule;
import cc.wecraft.octant.internal.stat.SimpleStatService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;
import java.util.UUID;

/**
 * stat 模块：属性定义、容器缓存与基础值持久化。
 *
 * <p>本模块依赖 data：基础值写入 {@code octant.stat} 数据域，关服前
 * {@link StatService#flush()} 提供耐久边界。修饰符只存在内存，玩家退出或
 * 切服时容器失效，业务在玩家进入后重新施加装备/Buff 加成。</p>
 *
 * <p>缓存上限来自 {@code modules/stat.yml} 的 {@code cache.maximum}；正常
 * 退出会主动失效，LRU 只用于兜底离线查询造成的缓存增长。</p>
 */
public final class StatModule implements OctantModule, Listener {

    public static final ModuleId ID = ModuleId.of("stat");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleStatService service;

    public StatModule(OctantApi api, JavaPlugin plugin) {
        this.api = api;
        this.plugin = plugin;
    }

    @Override
    public ModuleId id() {
        return ID;
    }

    @Override
    public Set<ModuleId> dependencies() {
        return Set.of(ConfigModule.ID, DataModule.ID);
    }

    @Override
    public void onEnable() {
        ConfigService configService = api.services().require(ConfigService.class);
        configService.saveDefault("modules/stat.yml", "modules/stat.yml");
        ConfigFile config = configService.load("modules/stat");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/stat.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"stat".equals(config.module())) {
            throw new IllegalStateException("modules/stat.yml module must be stat, got "
                    + config.module());
        }

        DataService data = api.services().require(DataService.class);
        int maximum = config.getInt("cache.maximum", 512);
        service = new SimpleStatService(plugin.getLogger(), data, maximum);
        try {
            api.services().register(StatService.class, service);
            api.capabilities().publish(Capability.STAT, service);
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            api.readiness().complete(ID);
        } catch (RuntimeException error) {
            api.capabilities().revoke(Capability.STAT);
            api.services().unregister(StatService.class);
            service = null;
            throw error;
        }
        plugin.getLogger().info("Stat module enabled: cache-max=" + maximum
                + ", keys=" + service.keys().size());
    }

    @Override
    public void onDisable() {
        HandlerList.unregisterAll(this);
        if (service != null) {
            try {
                service.flush();
            } catch (DataException error) {
                plugin.getLogger().warning("Stat flush before disable failed: " + error.getMessage());
            }
        }
        api.capabilities().revoke(Capability.STAT);
        api.services().unregister(StatService.class);
        service = null;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        invalidate(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        invalidate(event.getPlayer().getUniqueId());
    }

    private void invalidate(UUID playerId) {
        if (service != null) {
            service.invalidate(playerId);
        }
    }
}
