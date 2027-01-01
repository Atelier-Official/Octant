package cc.wecraft.octant.script;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.script.ExpressionEngine;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.script.ScriptSettings;
import cc.wecraft.octant.internal.script.SimpleExpressionEngine;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;

/**
 * script 模块：受限条件表达式引擎。
 *
 * <p>只做纯计算：读取 {@code modules/script.yml} 的限额与变量白名单，注册
 * {@link ExpressionEngine} 服务并发布 {@link Capability#SCRIPT}。模块本身不
 * 访问 Bukkit 状态，也不注册监听器；action 的 {@code require} 阶段在编译期与
 * 运行期通过服务查找按需取用，因此 script 关闭时其余技能仍可正常工作。</p>
 */
public final class ScriptModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("script");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleExpressionEngine engine;

    public ScriptModule(OctantApi api, JavaPlugin plugin) {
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
        configs.saveDefault("modules/script.yml", "modules/script.yml");
        ConfigFile config = configs.load("modules/script");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/script.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"script".equals(config.module())) {
            throw new IllegalStateException("modules/script.yml module must be script, got "
                    + config.module());
        }
        ScriptSettings settings;
        try {
            settings = ScriptSettings.from(config);
        } catch (IllegalArgumentException error) {
            throw new IllegalStateException("modules/script.yml 配置无效：" + error.getMessage(), error);
        }
        SimpleExpressionEngine created = new SimpleExpressionEngine(
                settings.limits(), Set.copyOf(settings.whitelist()));
        this.engine = created;
        api.services().register(ExpressionEngine.class, created);
        api.capabilities().publish(Capability.SCRIPT, created);
        api.readiness().complete(ID);
        plugin.getLogger().info("Script module enabled: variables=" + created.variables().size()
                + ", functions=" + created.functions().size()
                + ", limits=" + created.limits().maxLength()
                + "/" + created.limits().maxSteps()
                + "/" + created.limits().maxDepth()
                + "/" + created.limits().timeoutMillis() + "ms"
                + ", cache=" + created.limits().cacheSize());
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.SCRIPT);
        api.services().unregister(ExpressionEngine.class);
        engine = null;
    }
}
