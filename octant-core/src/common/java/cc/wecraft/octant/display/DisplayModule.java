package cc.wecraft.octant.display;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.display.DisplayService;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.display.SimpleDisplayService;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;

/**
 * display 模块：Bukkit 展示实体层。
 *
 * <p>只发布 {@link DisplayService}，负责创建、登记与回收文本/物品展示实体；
 * 读条进度、飘字文案与动画仍由业务或 work/action 侧驱动。text 模块不是硬依赖，
 * 关闭时退化为纯文本。</p>
 */
public final class DisplayModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("display");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleDisplayService service;

    public DisplayModule(OctantApi api, JavaPlugin plugin) {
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
        configs.saveDefault("modules/display.yml", "modules/display.yml");
        ConfigFile config = configs.load("modules/display");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/display.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"display".equals(config.module())) {
            throw new IllegalStateException("modules/display.yml module must be display, got "
                    + config.module());
        }
        int maxActive = config.getInt("limits.max-active", 128);
        service = new SimpleDisplayService(plugin, maxActive,
                () -> api.services().find(TextService.class).orElse(null));
        api.services().register(DisplayService.class, service);
        api.capabilities().publish(Capability.DISPLAY, service);
        api.readiness().complete(ID);
        plugin.getLogger().info("Display module enabled: max-active=" + maxActive);
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.DISPLAY);
        api.services().unregister(DisplayService.class);
        if (service != null) {
            service.shutdown();
            service = null;
        }
    }
}
