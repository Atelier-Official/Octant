package cc.wecraft.octant.kernel;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantEventBus;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.command.CommandService;
import cc.wecraft.octant.command.OctantCommand;
import cc.wecraft.octant.internal.command.PaperCommandService;
import cc.wecraft.octant.internal.diag.OctantDiagnostics;

/**
 * 内核模块：把调度器、事件总线、命令管理器与就绪门接入服务表。
 *
 * <p>内核本身由 OctantPlugin 创建，但按文档仍然是一个模块，这样启停矩阵、
 * 诊断命令和下游就绪判断看到的是同一种生命周期。</p>
 *
 * <p>命令管理器在 onLoad 已由插件入口创建，这里只负责发布服务、启动
 * PluginDisableEvent 监听并注册内置 /octant。把“创建”和“发布”分开，
 * 是为了让 config 等模块在 onEnable 中就能通过 {@code Octant.api().commands()}
 * 拿到同一个实例。</p>
 */
public final class KernelModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("kernel");

    private final OctantApi api;
    private final PaperCommandService commandService;
    private final OctantDiagnostics diagnostics;

    public KernelModule(OctantApi api, PaperCommandService commandService,
                        OctantDiagnostics diagnostics) {
        this.api = api;
        this.commandService = commandService;
        this.diagnostics = diagnostics;
    }

    @Override
    public ModuleId id() {
        return ID;
    }

    @Override
    public void onEnable() {
        api.services().register(OctantScheduler.class, api.scheduler());
        api.services().register(OctantEventBus.class, api.events());
        api.services().register(CommandService.class, commandService);
        api.capabilities().publish(Capability.KERNEL, api);

        // 先启动监听，再注册内置命令；这样即使后续模块注册失败，
        // 已注册的命令仍会随 Octant 卸载被兜底回收。
        commandService.start();
        commandService.register(OctantCommand.spec(api, diagnostics), "Octant");
        api.capabilities().publish(Capability.COMMAND, commandService);

        // 内核没有前置依赖，就绪门立即打开，config 等模块可以继续。
        api.readiness().complete(ID);
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.COMMAND);
        api.capabilities().revoke(Capability.KERNEL);
        api.services().unregister(CommandService.class);
        api.services().unregister(OctantScheduler.class);
        api.services().unregister(OctantEventBus.class);
        commandService.close();
        api.scheduler().cancelAll();
    }
}
