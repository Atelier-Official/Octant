package cc.wecraft.octant.config;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.internal.SimpleConfigService;
import org.bukkit.plugin.Plugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 配置模块：释放默认配置、加载 octant.yml 与 modules 配置、发布 ConfigService。
 *
 * <p>配置模块只负责读与暴露，不反向实例化其他模块；P1 由
 * {@code OctantPlugin} 在 config 就绪后按 {@code octant.yml} 的开关注册
 * 可选模块，模块管理权仍留在内核入口。</p>
 */
public final class ConfigModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("config");

    /** 文档定义的 17 个模块，用于读取开关并统计，不在这里实例化。 */
    private static final String[] MODULES = {
            "kernel", "config", "data", "text", "action", "ui",
            "item", "datapack", "resourcepack", "stat", "craft", "economy",
            "tx", "work", "display", "script", "animation"
    };

    private final OctantApi api;
    private final Plugin plugin;
    private SimpleConfigService service;
    private final Map<String, Boolean> moduleFlags = new LinkedHashMap<>();

    public ConfigModule(OctantApi api, Plugin plugin) {
        this.api = api;
        this.plugin = plugin;
    }

    @Override
    public ModuleId id() {
        return ID;
    }

    @Override
    public void onEnable() {
        // 默认文件只在缺失时写入，升级时不会覆盖服主已经改过的配置。
        Path dataDir = plugin.getDataFolder().toPath();
        if (!Files.exists(dataDir.resolve("octant.yml"))) {
            plugin.saveResource("octant.yml", false);
        }
        if (!Files.exists(dataDir.resolve("modules/config.yml"))) {
            plugin.saveResource("modules/config.yml", false);
        }

        service = new SimpleConfigService(plugin, plugin.getDataFolder().toPath());
        ConfigFile root = service.load("octant.yml");
        if (root.schemaVersion() != 1) {
            throw new IllegalStateException("octant.yml schema-version must be 1, got "
                    + root.schemaVersion());
        }

        for (String module : MODULES) {
            boolean fallback = module.equals("kernel") || module.equals("config");
            moduleFlags.put(module, root.getBoolean("modules." + module, fallback));
        }

        // 模块配置先加载一份，后续模块启用时可直接 get，不必重复读盘。
        service.load("modules/config");

        api.services().register(ConfigService.class, service);
        api.capabilities().publish(Capability.CONFIG, service);
        api.readiness().complete(ID);

        long enabled = moduleFlags.values().stream().filter(Boolean::booleanValue).count();
        plugin.getLogger().info("Config loaded: " + enabled + "/" + MODULES.length
                + " module(s) enabled in octant.yml");
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.CONFIG);
        api.services().unregister(ConfigService.class);
        service = null;
    }

    /** 诊断用：octant.yml 中的模块开关。 */
    public Map<String, Boolean> moduleFlags() {
        return Map.copyOf(moduleFlags);
    }
}
