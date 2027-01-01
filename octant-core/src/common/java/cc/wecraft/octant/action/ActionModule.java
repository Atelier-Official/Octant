package cc.wecraft.octant.action;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import cc.wecraft.octant.api.action.ActionService;
import cc.wecraft.octant.api.action.CustomTriggerService;
import cc.wecraft.octant.api.action.StageHandler;
import cc.wecraft.octant.api.action.StageRegistrationService;
import cc.wecraft.octant.api.action.StageRegistry;
import cc.wecraft.octant.api.action.TriggerRegistry;
import cc.wecraft.octant.api.animation.AnimationService;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.action.ActionCompilerSupport;
import cc.wecraft.octant.internal.action.ActionLimits;
import cc.wecraft.octant.internal.action.ActionSkillLoader;
import cc.wecraft.octant.internal.action.ActionTriggerRuntime;
import cc.wecraft.octant.internal.action.ActionTriggerTypes;
import cc.wecraft.octant.internal.action.ScriptRequireGate;
import cc.wecraft.octant.internal.action.SimpleActionRunner;
import cc.wecraft.octant.internal.action.SimpleActionService;
import cc.wecraft.octant.internal.action.SimpleCustomTriggerService;
import cc.wecraft.octant.internal.action.SimpleStageRegistrationService;
import cc.wecraft.octant.internal.action.SimpleStageRegistry;
import cc.wecraft.octant.internal.action.SimpleTriggerRegistry;
import cc.wecraft.octant.internal.action.StageCatalog;
import cc.wecraft.octant.internal.text.PlainTextService;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * action 模块：装配编译器、执行器、阶段/触发器注册表，并加载技能目录。
 *
 * <p>P2 基础版的边界：</p>
 * <ul>
 *   <li>技能权威目录是 {@code plugins/Octant/action/skills/*.yml}；</li>
 *   <li>冷却与权限在执行器内拦截；能量优先走可选的 {@code ActionEnergyProvider}，
 *       没有提供者时退回上下文变量，两者都缺失才视为未接入能量层；</li>
 *   <li>阶段全部在主线程执行，delay/repeat 通过调度器续接；</li>
 *   <li>重载只替换技能表，不重建调度器与监听器。</li>
 * </ul>
 */
public final class ActionModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("action");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleActionService service;
    private SimpleStageRegistrationService stageRegistration;
    private SimpleCustomTriggerService triggerRegistration;
    private ActionTriggerRuntime runtime;

    public ActionModule(OctantApi api, JavaPlugin plugin) {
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
        config.saveDefault("modules/action.yml", "modules/action.yml");
        ConfigFile file = config.load("modules/action");
        if (file.schemaVersion() != 1) {
            throw new IllegalStateException("modules/action.yml schema-version must be 1, got "
                    + file.schemaVersion());
        }
        if (!"action".equals(file.module())) {
            throw new IllegalStateException("modules/action.yml module must be action, got " + file.module());
        }

        ActionLimits limits = new ActionLimits(
                file.getInt("limits.max-stages", 64),
                file.getInt("limits.max-depth", 8),
                file.getInt("limits.max-targets", 16),
                file.getInt("limits.max-loops", 20));
        Map<String, Boolean> triggers = new LinkedHashMap<>();
        for (String type : ActionTriggerTypes.BUILTIN) {
            boolean value = file.getBoolean("triggers." + type,
                    file.getBoolean("triggers." + ActionTriggerTypes.configAlias(type), true));
            triggers.put(type, value);
        }

        TextService text = api.services().find(TextService.class).orElseGet(PlainTextService::new);
        StageCatalog catalog = new StageCatalog();
        SimpleStageRegistry stages = new SimpleStageRegistry(catalog);
        SimpleTriggerRegistry triggerRegistry = new SimpleTriggerRegistry(triggers);
        ScriptRequireGate requireGate = new ScriptRequireGate(
                () -> api.services().find(ExpressionEngine.class).orElse(null));
        ActionCompilerSupport compiler = new ActionCompilerSupport(catalog, limits, requireGate);
        Map<String, StageHandler> customStages = new ConcurrentHashMap<>();
        SimpleActionRunner runner = new SimpleActionRunner(
                api.scheduler(), text,
                () -> api.services().find(ActionEnergyProvider.class),
                customStages, requireGate,
                () -> api.services().find(ParticlePresetService.class).orElse(null),
                () -> api.services().find(AnimationService.class).orElse(null));
        service = new SimpleActionService(compiler, runner, stages, triggerRegistry);
        stageRegistration = new SimpleStageRegistrationService(catalog, customStages, service);

        ActionSkillLoader loader = new ActionSkillLoader(plugin, compiler);
        runtime = new ActionTriggerRuntime(service, api.scheduler());
        triggerRegistration = new SimpleCustomTriggerService(triggerRegistry, service, runtime);
        service.setReloadAction(() -> {
            loader.reload(service);
            runtime.refreshTimers();
        });
        loader.reload(service);

        plugin.getServer().getPluginManager().registerEvents(runtime, plugin);
        runtime.refreshTimers();

        api.services().register(ActionService.class, service);
        api.services().register(StageRegistry.class, stages);
        api.services().register(StageRegistrationService.class, stageRegistration);
        api.services().register(CustomTriggerService.class, triggerRegistration);
        api.services().register(TriggerRegistry.class, triggerRegistry);
        api.capabilities().publish(Capability.ACTION, service);
        api.readiness().complete(ID);
        plugin.getLogger().info("Action module enabled: " + service.all().size()
                + " skill(s), " + stages.descriptors().size() + " stage(s)");
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.ACTION);
        api.services().unregister(ActionService.class);
        api.services().unregister(StageRegistrationService.class);
        api.services().unregister(CustomTriggerService.class);
        api.services().unregister(StageRegistry.class);
        api.services().unregister(TriggerRegistry.class);
        if (stageRegistration != null) {
            stageRegistration.clear();
            stageRegistration = null;
        }
        if (triggerRegistration != null) {
            triggerRegistration.clear();
            triggerRegistration = null;
        }
        if (runtime != null) {
            runtime.close();
            runtime = null;
        }
        service = null;
    }
}
