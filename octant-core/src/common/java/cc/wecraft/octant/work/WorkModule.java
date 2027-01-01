package cc.wecraft.octant.work;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.work.WorkRecoveryService;
import cc.wecraft.octant.api.work.WorkService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.work.SimpleWorkService;
import cc.wecraft.octant.internal.work.WorkSessionStore;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;

/**
 * work 模块：主线程读条时序。
 *
 * <p>只发布 {@link WorkService}。读条时长、串行键、取消与终态事件是框架能力；
 * 成功判定、产出、扣费、品质都不在本模块出现。</p>
 */
public final class WorkModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("work");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleWorkService service;

    public WorkModule(OctantApi api, JavaPlugin plugin) {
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
        ConfigService configs = api.services().require(ConfigService.class);
        configs.saveDefault("modules/work.yml", "modules/work.yml");
        ConfigFile config = configs.load("modules/work");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/work.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"work".equals(config.module())) {
            throw new IllegalStateException("modules/work.yml module must be work, got "
                    + config.module());
        }
        int maxActive = config.getInt("limits.max-active", 256);
        int tickInterval = config.getInt("limits.tick-interval", 1);
        boolean persistence = config.getBoolean("persistence.enabled", true);
        String persistenceFile = config.getString("persistence.file", "work/sessions.yml");
        int saveInterval = config.getInt("persistence.save-interval-ticks", 20);
        WorkSessionStore store = persistence
                ? new WorkSessionStore(plugin, persistenceFile)
                : null;
        service = new SimpleWorkService(plugin, maxActive, tickInterval, store, saveInterval);
        service.start();
        api.services().register(WorkService.class, service);
        api.services().register(WorkRecoveryService.class, service);
        api.capabilities().publish(Capability.WORK, service);
        api.capabilities().publish(Capability.WORK_RECOVERY, service);
        api.readiness().complete(ID);
        plugin.getLogger().info("Work module enabled: max-active=" + maxActive
                + ", tick-interval=" + tickInterval
                + ", persistence=" + persistence
                + ", recovered=" + service.recoveredCount());
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.WORK_RECOVERY);
        api.capabilities().revoke(Capability.WORK);
        api.services().unregister(WorkRecoveryService.class);
        api.services().unregister(WorkService.class);
        if (service != null) {
            service.shutdown();
            service = null;
        }
    }
}
