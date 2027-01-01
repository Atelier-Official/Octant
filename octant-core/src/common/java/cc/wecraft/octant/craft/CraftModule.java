package cc.wecraft.octant.craft;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.craft.CraftService;
import cc.wecraft.octant.api.craft.CraftStationBreakEvent;
import cc.wecraft.octant.api.craft.CraftStationInteractEvent;
import cc.wecraft.octant.api.craft.CraftStationService;
import cc.wecraft.octant.api.craft.QualityRoll;
import cc.wecraft.octant.api.craft.RecipeBook;
import cc.wecraft.octant.api.craft.RecipeLoadReport;
import cc.wecraft.octant.api.craft.UnlockService;
import cc.wecraft.octant.api.item.ItemService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.craft.BukkitUnlockService;
import cc.wecraft.octant.internal.craft.SimpleCraftService;
import cc.wecraft.octant.internal.craft.SimpleCraftStationService;
import cc.wecraft.octant.internal.craft.SimpleQualityRoll;
import cc.wecraft.octant.item.ItemModule;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** craft 模块：配方报价、主线程读条、事务会话与取消回滚。 */
public final class CraftModule implements OctantModule, Listener {

    public static final ModuleId ID = ModuleId.of("craft");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private SimpleCraftService service;
    private SimpleCraftStationService stations;
    private boolean allowSneak;

    public CraftModule(OctantApi api, JavaPlugin plugin) {
        this.api = api;
        this.plugin = plugin;
    }

    @Override
    public ModuleId id() {
        return ID;
    }

    @Override
    public Set<ModuleId> dependencies() {
        return Set.of(ConfigModule.ID, ItemModule.ID);
    }

    @Override
    public void onEnable() {
        ConfigService configs = api.services().require(ConfigService.class);
        configs.saveDefault("modules/craft.yml", "modules/craft.yml");
        ConfigFile config = configs.load("modules/craft");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/craft.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"craft".equals(config.module())) {
            throw new IllegalStateException("modules/craft.yml module must be craft, got "
                    + config.module());
        }
        long maximumDuration = config.getLong("session.max-duration-ticks", 72000L);
        int historyMaximum = config.getInt("session.history-maximum", 256);
        long quoteTtl = config.getLong("session.quote-ttl-ticks", 6000L);
        boolean recipesEnabled = config.getBoolean("recipes.enabled", true);
        Path recipesDirectory = dataPath(config.getString("recipes.directory", "recipes"));
        boolean stationsEnabled = config.getBoolean("stations.enabled", true);
        allowSneak = config.getBoolean("stations.allow-sneak", false);
        boolean journalEnabled = config.getBoolean("journal.enabled", true);
        Path journalDirectory = journalEnabled
                ? dataPath(config.getString("journal.directory", "craft/journal")) : null;
        ItemService items = api.services().require(ItemService.class);
        service = new SimpleCraftService(api, items, configs, plugin.getLogger(),
                maximumDuration, historyMaximum, quoteTtl, recipesDirectory, journalDirectory);
        int configRecipes = 0;
        int recipeProblems = 0;
        int stationBindings = 0;
        String journalRecovery = "disabled";
        stations = new SimpleCraftStationService(plugin.getLogger());
        try {
            api.services().register(UnlockService.class, new BukkitUnlockService());
            api.services().register(QualityRoll.class, new SimpleQualityRoll());
            api.services().register(RecipeBook.class, service.recipes());
            api.services().register(CraftService.class, service);
            api.services().register(CraftStationService.class, stations);
            api.capabilities().publish(Capability.CRAFT, service);
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            if (recipesEnabled) {
                RecipeLoadReport report = service.reloadRecipes();
                configRecipes = report.loaded();
                recipeProblems = report.failed();
            }
            if (stationsEnabled) {
                stationBindings = bindConfiguredStations(config);
            }
            journalRecovery = journalEnabled ? service.recoverJournals() : "disabled";
            api.readiness().complete(ID);
        } catch (RuntimeException error) {
            cleanup();
            throw error;
        }
        plugin.getLogger().info("Craft module enabled: recipes=" + service.recipes().all().size()
                + ", history-max=" + historyMaximum + ", quote-ttl=" + quoteTtl
                + ", config-recipes=" + configRecipes + ", problems=" + recipeProblems
                + ", stations=" + stationBindings + ", journal=" + journalRecovery);
    }

    /** 相对路径落在插件数据目录下，绝对路径原样使用。 */
    private Path dataPath(String configured) {
        String value = configured == null ? "" : configured.trim();
        Path path = Path.of(value.isEmpty() ? "recipes" : value);
        return path.isAbsolute() ? path : plugin.getDataFolder().toPath().resolve(path);
    }

    /**
     * 读取 `stations.bindings`：键是工位 ID，值可以是单个方块 ID或列表。
     *
     * <p>未知方块与空工位只警告并跳过，不影响其他工位；同一方块被两个工位
     * 注册时由注册表保留后注册者并告警。</p>
     */
    private int bindConfiguredStations(ConfigFile config) {
        Map<String, Object> bindings = config.getSection("stations.bindings");
        int bound = 0;
        for (Map.Entry<String, Object> entry : bindings.entrySet()) {
            String station = entry.getKey() == null ? "" : entry.getKey().trim();
            if (station.isEmpty()) {
                plugin.getLogger().warning("Craft station with blank id skipped");
                continue;
            }
            for (String text : stationMaterials(entry.getValue(), station)) {
                Material material = Material.matchMaterial(text);
                if (material == null) {
                    plugin.getLogger().warning("Craft station " + station
                            + " references unknown block " + text);
                    continue;
                }
                stations.register(station, material);
                bound++;
            }
        }
        return bound;
    }

    /** 把 YAML 的单值或列表统一成方块 ID 列表，非字符串类型只告警。 */
    private List<String> stationMaterials(Object value, String station) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item).trim());
                }
            }
            return result;
        }
        if (value instanceof String text) {
            if (!text.isBlank()) {
                result.add(text.trim());
            }
            return result;
        }
        if (value != null) {
            plugin.getLogger().warning("Craft station " + station
                    + " must be a block id or list, got " + value.getClass().getSimpleName());
        }
        return result;
    }

    @Override
    public void onDisable() {
        HandlerList.unregisterAll(this);
        cleanup();
    }

    private void cleanup() {
        if (service != null) {
            service.close();
        }
        api.capabilities().revoke(Capability.CRAFT);
        api.services().unregister(CraftStationService.class);
        api.services().unregister(CraftService.class);
        api.services().unregister(RecipeBook.class);
        api.services().unregister(QualityRoll.class);
        api.services().unregister(UnlockService.class);
        service = null;
        stations = null;
    }

    /**
     * 右键工位方块：过滤副手、非右键与未允许的潜行交互，再交给业务事件。
     * 事件被取消表示业务已接管（通常打开了菜单），同时阻止原版方块界面。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStationInteract(PlayerInteractEvent event) {
        if (stations == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }
        boolean sneaking = event.getPlayer().isSneaking();
        if (sneaking && !allowSneak) {
            return;
        }
        String station = stations.stationAt(block).orElse(null);
        if (station == null) {
            return;
        }
        CraftStationInteractEvent stationEvent = new CraftStationInteractEvent(
                event.getPlayer(), station, block, EquipmentSlot.HAND, sneaking);
        plugin.getServer().getPluginManager().callEvent(stationEvent);
        if (stationEvent.isCancelled()) {
            event.setCancelled(true);
        }
    }

    /** 破坏工位方块：取消即保护工位；不取消时由业务决定是否回滚该工位会话。 */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStationBreak(BlockBreakEvent event) {
        if (stations == null) {
            return;
        }
        Block block = event.getBlock();
        String station = stations.stationAt(block).orElse(null);
        if (station == null) {
            return;
        }
        CraftStationBreakEvent stationEvent = new CraftStationBreakEvent(
                event.getPlayer(), station, block);
        plugin.getServer().getPluginManager().callEvent(stationEvent);
        if (stationEvent.isCancelled()) {
            event.setCancelled(true);
            return;
        }
        int cancelled = service == null ? 0 : service.cancelAtStation(station);
        if (cancelled > 0) {
            plugin.getLogger().info("Craft station " + station + " broken, cancelled "
                    + cancelled + " running session(s)");
        }
    }

    /**
     * 登录时回滚崩溃遗留的背包/经验快照。
     *
     * <p>启动期玩家必然不在线，离线快照会被保留；只有登录事件能真正执行恢复，
     * 所以这里必须在其他插件读取背包前完成，取 LOWEST 优先级。</p>
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        if (service == null) {
            return;
        }
        int recovered = service.recoverJournalsFor(event.getPlayer());
        if (recovered > 0) {
            plugin.getLogger().info("Craft journal recovered " + recovered
                    + " snapshot(s) on join for " + event.getPlayer().getName());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancel(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        cancel(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancel(event.getEntity().getUniqueId());
    }

    private void cancel(UUID playerId) {
        if (service != null) {
            service.cancelPlayer(playerId);
        }
    }
}
