package cc.wecraft.octant.text;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.text.TextException;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.text.PlainTextService;
import cc.wecraft.octant.internal.text.SimpleTextService;
import cc.wecraft.octant.internal.text.TextOptions;
import org.bukkit.plugin.Plugin;

import java.util.Set;

/**
 * 文本模块：释放 text.yml、构造解析器、发布 TextService。
 *
 * <p>关闭或启动失败时由入口注册 {@link PlainTextService}，下游仍能调用
 * TextService，只是失去样式与交互。这是“模块可关不连坐”的具体落点。</p>
 *
 * <p>strict 只影响单条模板：坏文案抛出 TextException，模块本身继续 ENABLED；
 * 配置错误（schema/module 不匹配）才让模块 FAILED。</p>
 */
public final class TextModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("text");

    private final OctantApi api;
    private final Plugin plugin;
    private SimpleTextService service;

    public TextModule(OctantApi api, Plugin plugin) {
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
        config.saveDefault("modules/text.yml", "modules/text.yml");
        ConfigFile file = config.load("modules/text");
        if (file.schemaVersion() != 1) {
            throw new TextException("modules/text.yml schema-version must be 1, got "
                    + file.schemaVersion(), java.util.List.of());
        }
        if (!"text".equals(file.module())) {
            throw new TextException("modules/text.yml module must be text, got " + file.module(),
                    java.util.List.of());
        }

        TextOptions options = new TextOptions(
                file.getInt("max-length", 4096),
                file.getInt("max-depth", 32),
                file.getInt("cache-size", 4096),
                file.getBoolean("strict", true),
                file.getBoolean("legacy-codes", false)
        );
        service = new SimpleTextService(options);
        try {
            api.services().register(TextService.class, service);
            api.capabilities().publish(Capability.TEXT, service);
            api.readiness().complete(ID);
        } catch (RuntimeException error) {
            // 发布中途失败时恢复降级实现，避免下游拿到半初始化的解析器。
            api.capabilities().revoke(Capability.TEXT);
            api.services().register(TextService.class, new PlainTextService());
            service = null;
            throw error;
        }
        plugin.getLogger().info("Text module enabled: max=" + options.maxLength()
                + ", depth=" + options.maxDepth() + ", cache=" + options.cacheSize()
                + ", strict=" + options.strict());
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.TEXT);
        api.services().register(TextService.class, new PlainTextService());
        service = null;
    }
}
