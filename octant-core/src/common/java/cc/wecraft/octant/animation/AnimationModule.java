package cc.wecraft.octant.animation;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.animation.AnimationService;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.animation.AnimationSettings;
import cc.wecraft.octant.internal.animation.AnimationYamlLoader;
import cc.wecraft.octant.internal.animation.SimpleAnimationService;
import cc.wecraft.octant.internal.animation.SimpleParticlePresetService;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Set;

/**
 * animation 模块：服务端关键帧时间线与粒子预设库 v1。
 *
 * <p>读取 {@code modules/animation.yml} 的限额、冲突策略与自定义预设，
 * 加载 {@code animations/*.yml} 时间线定义，注册 {@link AnimationService}
 * 与 {@link ParticlePresetService} 并发布 {@link Capability#ANIMATION}。
 * 模块不注册监听器，也不直接生成粒子；action 的 {@code particle} 阶段在
 * 运行期按服务注册表查找预设，因此 animation 关闭时其余模块仍可正常启动。</p>
 */
public final class AnimationModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("animation");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleAnimationService animationService;
    private SimpleParticlePresetService presetService;

    public AnimationModule(OctantApi api, JavaPlugin plugin) {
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
        configs.saveDefault("modules/animation.yml", "modules/animation.yml");
        ConfigFile config = configs.load("modules/animation");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/animation.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"animation".equals(config.module())) {
            throw new IllegalStateException("modules/animation.yml module must be animation, got "
                    + config.module());
        }
        AnimationSettings settings;
        try {
            settings = AnimationSettings.from(config);
        } catch (IllegalArgumentException error) {
            throw new IllegalStateException("modules/animation.yml 配置无效：" + error.getMessage(), error);
        }

        SimpleAnimationService createdAnimation = new SimpleAnimationService(
                api.scheduler(), settings.limits(), settings.conflictPolicy());
        SimpleParticlePresetService createdPresets = new SimpleParticlePresetService(
                settings.limits(), settings.presets());
        AnimationYamlLoader loader = new AnimationYamlLoader(plugin);
        AnimationYamlLoader.LoadReport report = loader.load(
                plugin.getDataFolder().toPath().resolve("animations"), createdAnimation);
        for (String message : report.messages()) {
            plugin.getLogger().warning("Animation load: " + message);
        }

        this.animationService = createdAnimation;
        this.presetService = createdPresets;
        api.services().register(AnimationService.class, createdAnimation);
        api.services().register(ParticlePresetService.class, createdPresets);
        api.capabilities().publish(Capability.ANIMATION, createdAnimation);
        api.readiness().complete(ID);
        plugin.getLogger().info("Animation module enabled: animations=" + report.loaded()
                + ", failed=" + report.failed()
                + ", presets=" + createdPresets.ids().size());
        plugin.getLogger().info("Animation limits: maxTracks=" + settings.limits().maxTracks()
                + ", maxKeyframes=" + settings.limits().maxKeyframesPerTrack()
                + ", maxDurationTicks=" + settings.limits().maxDurationTicks()
                + ", maxActive=" + settings.limits().maxActivePlaybacks()
                + ", maxParticles=" + settings.limits().maxParticlesPerPlay()
                + ", conflict=" + settings.conflictPolicy().key()
                + ", presets=" + createdPresets.ids().size());
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.ANIMATION);
        api.services().unregister(ParticlePresetService.class);
        api.services().unregister(AnimationService.class);
        if (animationService != null) {
            animationService.stopAll();
        }
        animationService = null;
        presetService = null;
    }
}
