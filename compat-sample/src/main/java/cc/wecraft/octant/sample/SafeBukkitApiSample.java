package cc.wecraft.octant.sample;

import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.platform.PlatformProfile;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;

/**
 * 下游安全 Bukkit API 子集的编译样例。
 *
 * <p>只使用 1.21.11 与 26.1.2 两版 Spigot API 都存在、且不依赖
 * CraftBukkit/NMS/Paper 扩展的类型与方法。构建时由 compat-sample
 * 子工程分别用 JDK 21 + 1.21.11 和 JDK 25 + 26.1.2 编译一次。</p>
 *
 * <p>这份源码是“清单可编译”的证据，不是推荐业务写法；正式下游
 * 仍应优先使用 Octant API，只有在没有对应抽象时才直接触 Bukkit。</p>
 */
@SuppressWarnings("deprecation")
public final class SafeBukkitApiSample extends JavaPlugin implements Listener {

    private NamespacedKey markerKey;
    private BukkitTask ticker;
    private final Attribute maxHealthAttribute = Attribute.MAX_HEALTH;

    @Override
    public void onEnable() {
        markerKey = new NamespacedKey(this, "safe_api_marker");
        PluginManager pluginManager = getServer().getPluginManager();
        pluginManager.registerEvents(this, this);
        BukkitScheduler scheduler = getServer().getScheduler();
        ticker = scheduler.runTaskTimer(this, this::tick, 20L, 20L);

        if (Octant.isInstalled()) {
            StatService stats = Octant.api().services().find(StatService.class).orElse(null);
            if (stats != null) {
                stats.definition(StatKey.parse("sample:safe")).ifPresent(definition ->
                        getLogger().info("safe-api stat: " + definition.key()));
            }
            PlatformProfile platform = Octant.api().platform();
            if (!platform.supports(PlatformCapability.ATTRIBUTE_APPLY)) {
                getLogger().info("safe-api sample: native attribute apply disabled");
            }
            getLogger().info("safe-api sample: api=" + Octant.api().apiVersion()
                    + " caps=" + platform.capabilityFingerprint());
        }
    }

    @Override
    public void onDisable() {
        if (ticker != null) {
            ticker.cancel();
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        World world = player.getWorld();
        PersistentDataContainer playerData = player.getPersistentDataContainer();
        playerData.set(markerKey, PersistentDataType.STRING, "joined");
        player.sendMessage("safe-api " + playerData.get(markerKey, PersistentDataType.STRING));
        getLogger().fine("safe-api join world=" + world.getName());

        Inventory inventory = player.getInventory();
        PlayerInventory playerInventory = player.getInventory();
        ItemStack[] contents = inventory.getContents();
        if (contents.length == 0) {
            return;
        }
        ItemStack hand = playerInventory.getItemInMainHand();
        if (hand.getType() == Material.AIR) {
            return;
        }
        ItemMeta meta = hand.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer().set(markerKey, PersistentDataType.INTEGER, 1);
            hand.setItemMeta(meta);
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        double finalDamage = event.getFinalDamage();
        if (finalDamage > 0.0) {
            DamageCause cause = event.getCause();
            getLogger().fine("safe-api damage=" + finalDamage + " cause=" + cause);
        }
        if (event.getEntity() instanceof LivingEntity living) {
            getLogger().fine("safe-api health=" + living.getHealth());
        }
    }

    @EventHandler
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();
        getLogger().fine("safe-api damager=" + damager.getType() + " entity=" + event.getEntity().getType());
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        Location to = to(event);
        if (to != null) {
            getLogger().fine("safe-api move world=" + to.getWorld().getName());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        event.getPlayer().getPersistentDataContainer().remove(markerKey);
    }

    @EventHandler
    public void onRegain(EntityRegainHealthEvent event) {
        if (event.getEntity() instanceof LivingEntity living) {
            getLogger().fine("safe-api regain=" + event.getAmount() + " health=" + living.getHealth());
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        InventoryType type = event.getView().getTopInventory().getType();
        if (type == InventoryType.PLAYER || type == InventoryType.CRAFTING) {
            getLogger().fine("safe-api click=" + event.getSlot() + " attr=" + maxHealthAttribute.getKey());
        }
    }

    private YamlConfiguration loadConfig(File file) {
        return YamlConfiguration.loadConfiguration(file);
    }

    private ConfigurationSection section(YamlConfiguration config, String path) {
        return config.getConfigurationSection(path);
    }

    private double currentMaxHealth(Player player) {
        AttributeInstance instance = player.getAttribute(Attribute.MAX_HEALTH);
        return instance == null ? 0.0 : instance.getValue();
    }

    private Entity asEntity(Player player) {
        return player;
    }

    private Location to(PlayerMoveEvent event) {
        return event.getTo();
    }

    private void fireCustomRegain(Player player, double amount) {
        EntityRegainHealthEvent event = new EntityRegainHealthEvent(asEntity(player), amount, RegainReason.CUSTOM);
        Bukkit.getPluginManager().callEvent(event);
        if (!event.isCancelled()) {
            double healed = Math.min(event.getAmount(), 10.0);
            player.setHealth(Math.min(currentMaxHealth(player), player.getHealth() + healed));
        }
    }

    private void tick() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isOnline()) {
                continue;
            }
            player.getPersistentDataContainer().has(markerKey, PersistentDataType.STRING);
        }
    }
}
