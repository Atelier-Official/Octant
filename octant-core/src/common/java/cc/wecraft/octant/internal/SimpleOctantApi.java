package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ApiVersion;
import cc.wecraft.octant.api.CapabilityBus;
import cc.wecraft.octant.api.ModuleRegistry;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantEventBus;
import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.ReadinessGate;
import cc.wecraft.octant.api.ServiceRegistry;
import cc.wecraft.octant.api.command.CommandService;
import cc.wecraft.octant.api.platform.PlatformProfile;
import org.bukkit.plugin.Plugin;

/**
 * 内核 API 的聚合实现。
 *
 * <p>只负责把注册表、就绪门、调度器、事件总线聚合起来；业务能力由各模块
 * 在 onEnable 中发布。调度器需要 Plugin 才能创建，因此构造时注入。</p>
 */
public final class SimpleOctantApi implements OctantApi {

    /** 原始描述符版本，供日志；语义比较使用 apiVersion。 */
    private final String version;

    /** 公开 API 版本；当前与构件版本同步。 */
    private final ApiVersion apiVersion;

    /** 平台画像快照；构造期读取一次，避免下游每次判断都碰 Bukkit。 */
    private final PlatformProfile platform;

    /** 模块注册表：去重、拓扑排序、生命周期调度。 */
    private final SimpleModuleRegistry modules = new SimpleModuleRegistry();

    /** 能力总线：模块级功能位。 */
    private final SimpleCapabilityBus capabilities = new SimpleCapabilityBus();

    /** 服务表：具体接口实现。 */
    private final SimpleServiceRegistry services = new SimpleServiceRegistry();

    /** 就绪门：模块启用后触发下游回调。 */
    private final SimpleReadinessGate readiness = new SimpleReadinessGate();

    /** 调度器：统一下游的 tick 调度。 */
    private final BukkitScheduler scheduler;

    /** Octant 内部事件总线。 */
    private final SimpleEventBus events = new SimpleEventBus();

    /**
     * 命令管理器在 onLoad 创建并安装；模块 onEnable 之前一定可用。
     * volatile 是为了让只读的异步诊断代码看到完整引用，不保护命令表本身。
     */
    private volatile CommandService commands;

    public SimpleOctantApi(Plugin plugin) {
        this.version = plugin.getDescription().getVersion();
        this.apiVersion = ApiVersion.parse(version);
        this.platform = new SimplePlatformProfile();
        this.scheduler = new BukkitScheduler(plugin);
    }

    /**
     * 内核入口安装命令管理器。只允许安装一次，防止重载时换掉旧实例、
     * 而下游还握着旧句柄。
     */
    public void installCommands(CommandService service) {
        if (commands != null) {
            throw new IllegalStateException("command service already installed");
        }
        commands = service;
    }

    @Override
    public ApiVersion apiVersion() {
        return apiVersion;
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public PlatformProfile platform() {
        return platform;
    }

    @Override
    public ModuleRegistry modules() {
        return modules;
    }

    @Override
    public CapabilityBus capabilities() {
        return capabilities;
    }

    @Override
    public ServiceRegistry services() {
        return services;
    }

    @Override
    public ReadinessGate readiness() {
        return readiness;
    }

    @Override
    public OctantScheduler scheduler() {
        return scheduler;
    }

    @Override
    public OctantEventBus events() {
        return events;
    }

    @Override
    public CommandService commands() {
        CommandService value = commands;
        if (value == null) {
            throw new IllegalStateException("command service not installed yet");
        }
        return value;
    }
}
