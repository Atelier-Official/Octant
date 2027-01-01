package cc.wecraft.octant;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleState;
import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.ProbeCounter;
import cc.wecraft.octant.api.attribute.AttributeService;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.action.ActionModule;
import cc.wecraft.octant.animation.AnimationModule;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.craft.CraftModule;
import cc.wecraft.octant.data.DataModule;
import cc.wecraft.octant.datapack.DataPackModule;
import cc.wecraft.octant.economy.EconomyModule;
import cc.wecraft.octant.internal.OctantPlatform;
import cc.wecraft.octant.internal.SimpleOctantApi;
import cc.wecraft.octant.internal.attribute.SimpleAttributeService;
import cc.wecraft.octant.internal.command.PaperCommandService;
import cc.wecraft.octant.internal.diag.OctantDiagnostics;
import cc.wecraft.octant.internal.text.PlainTextService;
import cc.wecraft.octant.item.ItemModule;
import cc.wecraft.octant.kernel.KernelModule;
import cc.wecraft.octant.resourcepack.ResourcePackModule;
import cc.wecraft.octant.script.ScriptModule;
import cc.wecraft.octant.stat.StatModule;
import cc.wecraft.octant.text.TextModule;
import cc.wecraft.octant.tx.TxModule;
import cc.wecraft.octant.ui.UiModule;
import cc.wecraft.octant.display.DisplayModule;
import cc.wecraft.octant.work.WorkModule;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Octant 内核的 Paper 插件入口。
 *
 * <p>这个类只做四件事：创建 API、注册内置模块、发布平台能力、驱动生命周期。
 * 业务能力一律放在模块里，内核不直接实现 UI、物品、数据等功能。</p>
 *
 * <p>1.21 与 26.x 共用本类；版本差异由 {@link OctantPlatform#line()} 通过
 * 探测本构件内的平台 loader 资源判定，不依赖 loader 与主类之间的静态字段
 * （两者在 Paper 中分属不同类加载器）。</p>
 */
public final class OctantPlugin extends JavaPlugin {

    /** 内核 API 实例；onLoad 创建，onDisable 后不再使用。 */
    private SimpleOctantApi api;

    /** 统一命令管理器；onLoad 创建并安装到 API，onDisable 关闭。 */
    private PaperCommandService commandService;

    /** 原生属性桥接；随内核启用，缺失属性时只返回空，不影响模块启动。 */
    private SimpleAttributeService attributeService;

    /**
     * onLoad 阶段：Paper 已完成插件类加载，但服务端尚未启用插件。
     *
     * <p>这里只创建 API、命令管理器和模块并安装静态入口；不读配置、不连数据库、
     * 不注册监听器，保证内核加载足够快。</p>
     */
    @Override
    public void onLoad() {
        api = new SimpleOctantApi(this);
        commandService = new PaperCommandService(this);
        api.installCommands(commandService);

        // 内置模块按依赖顺序注册：kernel 无前置，config 依赖 kernel。
        OctantDiagnostics diagnostics = new OctantDiagnostics(
                api, getDataFolder().toPath(), getServer().getName(), getLogger());
        api.modules().register(new KernelModule(api, commandService, diagnostics));
        api.modules().register(new ConfigModule(api, this));

        Octant.install(api);
        getLogger().info("Octant kernel loaded for " + OctantPlatform.line());
    }

    /**
     * onEnable 阶段：服务端已就绪，开始发布平台能力并启用模块。
     *
     * <p>平台能力先发布，模块在 onEnable 中即可查询；KERNEL 能力由
     * {@link KernelModule} 发布，避免内核入口和模块各发布一次。</p>
     */
    @Override
    public void onEnable() {
        // O10：Folia 不在 1.2.0 支持范围。描述符已声明 folia-supported:false，
        // 这里再做一次运行期兜底，避免外部改描述符后静默进入不支持的调度模型。
        if (api.platform().folia()) {
            getLogger().severe("Octant does not support Folia; Regionized scheduler is not implemented. "
                    + "Disable this plugin on Folia or use Spigot/Paper.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        Capability platform = "v26".equals(OctantPlatform.line())
                ? Capability.PLATFORM_V26
                : Capability.PLATFORM_V121;
        api.capabilities().publish(platform, OctantPlatform.line());
        api.capabilities().publish(Capability.PLATFORM_PROFILE, api.platform().fingerprint());

        // 原生属性桥接先于模块发布：stat/物品/下游都可能在 onEnable 里查它。
        // 服务本身不修改任何属性，只有下游显式 apply 时才写修饰符。
        attributeService = new SimpleAttributeService(api.platform());
        api.services().register(AttributeService.class, attributeService);
        api.capabilities().publish(Capability.ATTRIBUTE, attributeService);
        getLogger().info("Octant attribute bridge: attributes=" + attributeService.size());

        String fingerprint = api.platform().fingerprint();
        getLogger().info("Octant platform: " + fingerprint);
        getLogger().info("Octant platform capabilities: " + api.platform().capabilityFingerprint());
        if (api.platform().compatible()) {
            getLogger().warning("Octant platform is in compat mode (unverified 26.x minor): "
                    + api.platform().serverVersion()
                    + "; optional capabilities are disabled where the bitmask is false: "
                    + api.platform().capabilityFingerprint());
        }

        // P0 类共享探针基线；正式模块启用前归零，避免受上一次启动残留影响。
        ProbeCounter.reset();

        // 第一阶段只启用 kernel/config：config 必须先读 octant.yml，
        // 后续模块才知道自己是否被服主开启。P1 不在 onLoad 阶段读配置，
        // 保持“加载快、失败面小”的启动约定。
        api.modules().enableAll();
        registerConfiguredModules();
        // 第二阶段启用按配置注册的可选模块；已启用的 kernel/config 会被跳过。
        api.modules().enableAll();

        long enabled = api.modules().order().stream()
                .filter(id -> api.modules().state(id) == ModuleState.ENABLED)
                .count();
        getLogger().info("Octant ready: " + enabled + " module(s)");
    }

    /**
     * 按 octant.yml 的模块开关注册可选模块。
     *
     * <p>P1 仍由入口代码持有模块清单，而不是让 config 模块反向 new 其他模块；
     * 这样模块依赖图、生命周期和失败归属仍在内核一侧。等模块数量变多后可以
     * 把清单迁到独立的 ModuleCatalog，但不会改变本方法的语义。</p>
     */
    private void registerConfiguredModules() {
        // 文本服务始终先注册纯文本降级实现：即使 config 模块失败或 text 关闭，
        // 下游仍可调用 TextService；text 开启后 TextModule 会覆盖同一接口。
        api.services().register(TextService.class, new PlainTextService());

        ConfigService config = api.services().find(ConfigService.class).orElse(null);
        if (config == null) {
            // config 模块失败时没有可信开关，选择性模块一律不注册。
            return;
        }
        ConfigFile root = config.get("octant");
        if (root == null) {
            return;
        }
        if (root.getBoolean("modules.text", false)
                && !api.modules().order().contains(TextModule.ID)) {
            api.modules().register(new TextModule(api, this));
        }
        if (root.getBoolean("modules.data", false)
                && !api.modules().order().contains(DataModule.ID)) {
            api.modules().register(new DataModule(api, this));
        }
        // script 必须注册在 action 之前：action 启用时会立即编译技能目录，
        // 含 require 阶段的技能需要此时已经能查到 ExpressionEngine。
        if (root.getBoolean("modules.script", false)
                && !api.modules().order().contains(ScriptModule.ID)) {
            api.modules().register(new ScriptModule(api, this));
        }
        if (root.getBoolean("modules.action", false)
                && !api.modules().order().contains(ActionModule.ID)) {
            api.modules().register(new ActionModule(api, this));
        }
        if (root.getBoolean("modules.ui", false)
                && !api.modules().order().contains(UiModule.ID)) {
            api.modules().register(new UiModule(api, this));
        }
        if (root.getBoolean("modules.item", true)
                && !api.modules().order().contains(ItemModule.ID)) {
            api.modules().register(new ItemModule(api, this));
        }
        if (root.getBoolean("modules.datapack", false)
                && !api.modules().order().contains(DataPackModule.ID)) {
            api.modules().register(new DataPackModule(api, this));
        }
        if (root.getBoolean("modules.resourcepack", false)
                && !api.modules().order().contains(ResourcePackModule.ID)) {
            api.modules().register(new ResourcePackModule(api, this));
        }
        if (root.getBoolean("modules.stat", false)
                && !api.modules().order().contains(StatModule.ID)) {
            api.modules().register(new StatModule(api, this));
        }
        if (root.getBoolean("modules.craft", false)
                && !api.modules().order().contains(CraftModule.ID)) {
            // craft 的硬依赖是 item；item 被关闭时只跳过 craft，不让缺失依赖
            // 在拓扑排序阶段拖垮其他可选模块。
            if (api.modules().order().contains(ItemModule.ID)) {
                api.modules().register(new CraftModule(api, this));
            } else {
                getLogger().warning("Craft module requested but item is disabled; skipping craft");
            }
        }
        if (root.getBoolean("modules.economy", false)
                && !api.modules().order().contains(EconomyModule.ID)) {
            api.modules().register(new EconomyModule(api, this));
        }
        if (root.getBoolean("modules.tx", false)
                && !api.modules().order().contains(TxModule.ID)) {
            api.modules().register(new TxModule(api, this));
        }
        if (root.getBoolean("modules.work", false)
                && !api.modules().order().contains(WorkModule.ID)) {
            api.modules().register(new WorkModule(api, this));
        }
        if (root.getBoolean("modules.display", false)
                && !api.modules().order().contains(DisplayModule.ID)) {
            api.modules().register(new DisplayModule(api, this));
        }
        if (root.getBoolean("modules.animation", false)
                && !api.modules().order().contains(AnimationModule.ID)) {
            api.modules().register(new AnimationModule(api, this));
        }
    }

    /**
     * onDisable 阶段：先注销命令，再逆序关闭模块，最后撤销平台能力与静态入口。
     *
     * <p>顺序与启用相反；如果先卸载静态入口，模块在 onDisable 中调用
     * {@code Octant.api()} 会抛异常。</p>
     */
    @Override
    public void onDisable() {
        if (api != null) {
            api.modules().disableAll();
            // KernelModule 已经注销命令；这里再关一次是幂等兜底，
            // 覆盖“模块未能启用就关服”或 kernel 提前失败的情况。
            if (commandService != null) {
                commandService.close();
            }
            api.capabilities().revoke(Capability.PLATFORM_V121);
            api.capabilities().revoke(Capability.PLATFORM_V26);
            api.capabilities().revoke(Capability.PLATFORM_PROFILE);
            api.capabilities().revoke(Capability.ATTRIBUTE);
            api.services().unregister(AttributeService.class);
            attributeService = null;
        }
        Octant.uninstall();
    }
}
