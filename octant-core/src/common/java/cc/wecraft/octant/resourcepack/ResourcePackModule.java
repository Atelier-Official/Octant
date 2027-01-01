package cc.wecraft.octant.resourcepack;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.resourcepack.AssetLimits;
import cc.wecraft.octant.api.resourcepack.ModelDataAllocator;
import cc.wecraft.octant.api.resourcepack.ResourcePackAssetService;
import cc.wecraft.octant.api.resourcepack.ResourcePackService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.resourcepack.SimpleModelDataAllocator;
import cc.wecraft.octant.internal.resourcepack.SimpleResourcePackAssetService;
import cc.wecraft.octant.internal.resourcepack.SimpleResourcePackService;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.Set;

/**
 * resourcepack 模块：构建资源包 ZIP 与分配 {@code custom_model_data} 编号。
 *
 * <p>本模块不直接给玩家下发资源包，也不写 {@code server.properties}。它只产出
 * 可托管的 ZIP、SHA-1 与稳定编号，服务器 / 下游插件决定 URL、强制策略与合并方式。</p>
 */
public final class ResourcePackModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("resourcepack");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleResourcePackService packService;
    private SimpleModelDataAllocator modelDataAllocator;
    private SimpleResourcePackAssetService assetService;
    private ConfigFile config;

    public ResourcePackModule(OctantApi api, JavaPlugin plugin) {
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
        ConfigService configService = api.services().require(ConfigService.class);
        configService.saveDefault("modules/resourcepack.yml", "modules/resourcepack.yml");
        config = configService.load("modules/resourcepack");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/resourcepack.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"resourcepack".equals(config.module())) {
            throw new IllegalStateException("modules/resourcepack.yml module must be resourcepack, got "
                    + config.module());
        }

        Path output = plugin.getDataFolder().toPath()
                .resolve(config.getString("output-directory", "resourcepacks"));
        packService = new SimpleResourcePackService(plugin, output);
        Path modelDataFile = plugin.getDataFolder().toPath()
                .resolve(config.getString("model-data.file", "model-data.yml"));
        int min = config.getInt("model-data.min", 1000);
        int max = config.getInt("model-data.max", 32000);
        modelDataAllocator = new SimpleModelDataAllocator(plugin, modelDataFile, min, max);

        long maxTextureBytes = config.getLong("assets.max-texture-bytes",
                AssetLimits.DEFAULT_MAX_TEXTURE_BYTES);
        long maxPackBytes = config.getLong("assets.max-pack-bytes",
                AssetLimits.DEFAULT_MAX_PACK_BYTES);
        AssetLimits assetLimits;
        try {
            assetLimits = new AssetLimits(maxTextureBytes, maxPackBytes);
        } catch (IllegalArgumentException error) {
            throw new IllegalStateException("modules/resourcepack.yml assets limits invalid: "
                    + error.getMessage(), error);
        }
        assetService = new SimpleResourcePackAssetService(assetLimits);

        api.services().register(ResourcePackService.class, packService);
        api.services().register(ModelDataAllocator.class, modelDataAllocator);
        api.services().register(ResourcePackAssetService.class, assetService);
        api.capabilities().publish(Capability.RESOURCEPACK, packService);
        api.readiness().complete(ID);
        plugin.getLogger().info("Resource pack output: " + output);
        plugin.getLogger().info("Model data range: " + min + ".." + max
                + ", allocated=" + modelDataAllocator.allocations().size());
        plugin.getLogger().info("Asset limits: maxTextureBytes=" + assetLimits.maxTextureBytes()
                + ", maxPackBytes=" + assetLimits.maxPackBytes());
    }

    @Override
    public void onDisable() {
        api.capabilities().revoke(Capability.RESOURCEPACK);
        api.services().unregister(ResourcePackAssetService.class);
        api.services().unregister(ModelDataAllocator.class);
        api.services().unregister(ResourcePackService.class);
        assetService = null;
        modelDataAllocator = null;
        packService = null;
        config = null;
    }
}
