package cc.wecraft.octant.data;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.data.SimpleDataService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.Set;

/**
 * 数据模块：释放 data.yml、打开 SQLite/MySQL、发布 DataService。
 *
 * <p>依赖 config 模块，因为数据库路径、busy-timeout、MySQL 连接参数等来自
 * {@code modules/data.yml}；kernel 只提供调度与命令，不需要显式依赖。
 * 打开失败时本模块标记 FAILED，但 kernel/config 继续可用，这是“模块可关
 * 不连坐”的最低验收。</p>
 *
 * <p>P1 默认 SQLite；1.2.0 增加 MySQL 后端。两种后端共用同一套仓储、缓存
 * 和写队列，切换只改配置，不改下游代码。</p>
 */
public final class DataModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("data");

    private final OctantApi api;
    private final Plugin plugin;
    private SimpleDataService service;

    public DataModule(OctantApi api, Plugin plugin) {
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
        config.saveDefault("modules/data.yml", "modules/data.yml");
        ConfigFile file = config.load("modules/data");
        if (file.schemaVersion() != 1) {
            throw new DataException("modules/data.yml schema-version must be 1, got "
                    + file.schemaVersion());
        }
        if (!"data".equals(file.module())) {
            throw new DataException("modules/data.yml module must be data, got " + file.module());
        }

        service = new SimpleDataService(plugin.getLogger(), plugin.getDataFolder().toPath(), file,
                DataModule::isPrimaryThread);
        try {
            api.services().register(DataService.class, service);
            api.capabilities().publish(Capability.DATA, service);
            api.readiness().complete(ID);
        } catch (RuntimeException error) {
            // 发布失败时立即撤销半发布的服务与能力，并关掉已打开的连接，
            // 避免模块 FAILED 后下游仍拿到一个不可用的 DataService。
            api.capabilities().revoke(Capability.DATA);
            api.services().unregister(DataService.class);
            service.close();
            service = null;
            throw error;
        }
        plugin.getLogger().info("Data module enabled: " + service.description());
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.DATA);
        api.services().unregister(DataService.class);
        if (service != null) {
            service.close();
            service = null;
        }
    }

    private static boolean isPrimaryThread() {
        try {
            return Bukkit.getServer() == null || Bukkit.isPrimaryThread();
        } catch (RuntimeException | LinkageError ignored) {
            return true;
        }
    }
}
