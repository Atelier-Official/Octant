package cc.wecraft.octant.economy;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.economy.EconomyProvider;
import cc.wecraft.octant.api.economy.EconomyService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.economy.PlayerPointsProvider;
import cc.wecraft.octant.internal.economy.SimpleEconomyService;
import cc.wecraft.octant.internal.economy.VaultEconomyProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * economy 模块：把 Vault 与 PlayerPoints 收进统一门面，下游不再各写探测代码。
 *
 * <p>注册的是 {@link EconomyService}，能力位是 {@link Capability#ECONOMY}。
 * 没有任何后端时模块仍然启用，只打一条警告并让调用降级为“余额 0、
 * 扣款失败”，避免测试服缺少经济插件导致整条业务链路起不来。</p>
 */
public final class EconomyModule implements OctantModule {

    public static final ModuleId ID = ModuleId.of("economy");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleEconomyService service;

    public EconomyModule(OctantApi api, JavaPlugin plugin) {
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
        configs.saveDefault("modules/economy.yml", "modules/economy.yml");
        ConfigFile config = configs.load("modules/economy");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/economy.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"economy".equals(config.module())) {
            throw new IllegalStateException("modules/economy.yml module must be economy, got "
                    + config.module());
        }
        boolean vaultEnabled = config.getBoolean("providers.vault", true);
        boolean pointsEnabled = config.getBoolean("providers.playerpoints", true);
        List<String> preferred = config.getStringList("providers.preferred");
        List<EconomyProvider> providers = new ArrayList<>();
        if (vaultEnabled) {
            providers.add(new VaultEconomyProvider(plugin.getLogger()));
        }
        if (pointsEnabled) {
            providers.add(new PlayerPointsProvider(plugin.getLogger()));
        }
        service = new SimpleEconomyService(providers, preferred, plugin.getLogger());
        try {
            api.services().register(EconomyService.class, service);
            api.capabilities().publish(Capability.ECONOMY, service);
            api.readiness().complete(ID);
        } catch (RuntimeException error) {
            cleanup();
            throw error;
        }
        if (service.available()) {
            plugin.getLogger().info("Economy module enabled: " + service.describe()
                    + ", active=" + service.activeName()
                    + ", currency=" + service.defaultCurrency()
                    + ", fractions=" + service.fractionalDigits());
        } else {
            plugin.getLogger().warning("Economy module enabled without provider: "
                    + service.describe() + "; downstream balance=0, withdraw/deposit fail");
        }
    }

    @Override
    public void onDisable() {
        cleanup();
    }

    private void cleanup() {
        api.capabilities().revoke(Capability.ECONOMY);
        api.services().unregister(EconomyService.class);
        service = null;
    }
}
