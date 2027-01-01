package cc.wecraft.octant.tx;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.OctantModule;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.economy.EconomyService;
import cc.wecraft.octant.api.item.ItemService;
import cc.wecraft.octant.api.tx.IdempotencyService;
import cc.wecraft.octant.api.tx.Ledger;
import cc.wecraft.octant.api.tx.TicketService;
import cc.wecraft.octant.api.tx.TxStatus;
import cc.wecraft.octant.api.tx.TxStatusService;
import cc.wecraft.octant.config.ConfigModule;
import cc.wecraft.octant.internal.tx.FileIdempotencyService;
import cc.wecraft.octant.internal.tx.InventoryLedger;
import cc.wecraft.octant.internal.tx.LedgerStore;
import cc.wecraft.octant.internal.tx.MetricsLedger;
import cc.wecraft.octant.internal.tx.SimpleTicketService;
import cc.wecraft.octant.internal.tx.TxJournalHandle;
import cc.wecraft.octant.internal.tx.TxMetrics;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.logging.Level;

/**
 * tx 模块：通用资源事务。
 *
 * <p>只发布两个服务：{@link Ledger} 与 {@link TicketService}。配方、工位、品质、
 * 成功率一律不在本模块出现；下游先算业务，再把资源清单交给这里。</p>
 *
 * <p>没有 {@code item} 能力时不注册账本（无法安全扣背包），但仍注册票据服务。
 * 账本快照落盘后，玩家登录时恢复崩溃残留的事务。</p>
 */
public final class TxModule implements OctantModule, Listener {

    public static final ModuleId ID = ModuleId.of("tx");

    private final OctantApi api;
    private final JavaPlugin plugin;
    private InventoryLedger ledger;
    private LedgerStore journalStore;
    private TxMetrics metrics;
    private OctantTask retentionTask;

    public TxModule(OctantApi api, JavaPlugin plugin) {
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
        configs.saveDefault("modules/tx.yml", "modules/tx.yml");
        ConfigFile config = configs.load("modules/tx");
        if (config.schemaVersion() != 1) {
            throw new IllegalStateException("modules/tx.yml schema-version must be 1, got "
                    + config.schemaVersion());
        }
        if (!"tx".equals(config.module())) {
            throw new IllegalStateException("modules/tx.yml module must be tx, got "
                    + config.module());
        }
        boolean ledgerEnabled = config.getBoolean("ledger.enabled", true);
        int ticketCapacity = config.getInt("ticket.capacity", 1024);
        boolean journalEnabled = config.getBoolean("ledger.journal.enabled", true);
        String journalMode = config.getString("ledger.journal.mode", "sync").trim().toLowerCase();
        if (!"async".equals(journalMode) && !"sync".equals(journalMode)) {
            plugin.getLogger().warning("Tx journal mode '" + journalMode + "' is invalid; using sync");
            journalMode = "sync";
        }
        boolean asyncJournal = "async".equals(journalMode);
        String recovery = config.getString("ledger.recovery", "automatic");
        boolean automaticRecovery = !"business".equalsIgnoreCase(recovery);
        Path journalDirectory = journalEnabled
                ? dataPath(config.getString("ledger.journal.directory", "tx/journal")) : null;
        boolean idempotencyEnabled = config.getBoolean("idempotency.enabled", true);
        Duration doneRetention = config.getDuration("idempotency.done-retention", Duration.ofDays(7));
        Duration purgeInterval = config.getDuration("idempotency.purge-interval", Duration.ofHours(1));

        TicketService tickets = new SimpleTicketService(ticketCapacity);
        api.services().register(TicketService.class, tickets);
        metrics = new TxMetrics();

        IdempotencyService idempotency = null;
        if (idempotencyEnabled) {
            idempotency = new FileIdempotencyService(
                    dataPath(config.getString("idempotency.file", "tx/idempotency.yml")),
                    plugin.getLogger());
            api.services().register(IdempotencyService.class, idempotency);
            long doneRetentionMillis = Math.max(0, doneRetention.toMillis());
            int purged = idempotency.purge("", doneRetentionMillis);
            plugin.getLogger().info("Tx idempotency retention: done=" + doneRetention
                    + ", interval=" + purgeInterval + ", purged=" + purged);
            long purgeIntervalMillis = purgeInterval.toMillis();
            if (purgeIntervalMillis > 0) {
                long periodTicks = Math.max(1, purgeIntervalMillis / 50);
                final IdempotencyService idempotencyService = idempotency;
                retentionTask = api.scheduler().timer(periodTicks, periodTicks, () -> {
                    try {
                        int removed = idempotencyService.purge("", doneRetentionMillis);
                        if (removed > 0) {
                            plugin.getLogger().info("Tx idempotency retention purged " + removed + " record(s)");
                        }
                    } catch (RuntimeException error) {
                        plugin.getLogger().log(Level.WARNING, "Tx idempotency purge failed", error);
                    }
                });
            }
        }

        String ledgerState = "disabled";
        int journalPending = 0;
        if (ledgerEnabled) {
            ItemService items = api.services().find(ItemService.class).orElse(null);
            if (items == null) {
                ledgerState = "skipped:item-off";
                plugin.getLogger().warning("Tx ledger requested but item is disabled; ledger skipped");
            } else {
                LedgerStore store = journalEnabled
                        ? new LedgerStore(journalDirectory, plugin.getLogger(), asyncJournal) : null;
                journalStore = store;
                ledger = new InventoryLedger(items,
                        () -> api.services().find(EconomyService.class).orElse(null),
                        store, plugin.getLogger());
                api.services().register(Ledger.class, new MetricsLedger(ledger, metrics));
                if (automaticRecovery) {
                    plugin.getServer().getPluginManager().registerEvents(this, plugin);
                }
                ledgerState = journalEnabled
                        ? (automaticRecovery ? "inventory+journal" : "inventory+business-recovery")
                        : "inventory";
                journalPending = store == null ? 0 : store.size();
            }
        }
        final IdempotencyService idempotencyRef = idempotency;
        api.services().register(TxJournalHandle.class, new TxJournalHandle(
                journalStore, ledger != null && journalEnabled ? journalMode : "off"));
        api.services().register(TxStatusService.class, () -> {
            int open = ledger == null ? 0 : ledger.openCount();
            TxMetrics counters = metrics;
            return new TxStatus(counters == null ? 0 : counters.begins(),
                    counters == null ? 0 : counters.settles(),
                    counters == null ? 0 : counters.commits(),
                    counters == null ? 0 : counters.rollbacks(),
                    counters == null ? 0 : counters.failures(),
                    open, tickets.size(),
                    idempotencyRef == null ? 0 : idempotencyRef.size(),
                    ledger != null, automaticRecovery ? "automatic" : "business");
        });
        api.capabilities().publish(Capability.TX, tickets);
        api.readiness().complete(ID);
        plugin.getLogger().info("Tx module enabled: ledger=" + ledgerState
                + ", recovery=" + (automaticRecovery ? "automatic" : "business")
                + ", ticket-capacity=" + ticketCapacity
                + ", journal-mode=" + (journalEnabled ? journalMode : "off")
                + ", journal-pending=" + journalPending
                + ", idempotency=" + (idempotency == null ? "off" : "file:" + idempotency.size()));
    }

    @Override
    public void onDisable() {
        HandlerList.unregisterAll(this);
        if (retentionTask != null) {
            retentionTask.cancel();
            retentionTask = null;
        }
        api.capabilities().revoke(Capability.TX);
        api.services().unregister(TxJournalHandle.class);
        api.services().unregister(TxStatusService.class);
        api.services().unregister(Ledger.class);
        api.services().unregister(TicketService.class);
        api.services().unregister(IdempotencyService.class);
        ledger = null;
        if (journalStore != null) {
            journalStore.close();
            journalStore = null;
        }
        metrics = null;
    }

    /** 登录时恢复崩溃残留的账本快照；必须在其他插件读取背包前完成。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        if (ledger != null) {
            ledger.recover(event.getPlayer());
        }
    }

    private Path dataPath(String configured) {
        String value = configured == null ? "" : configured.trim();
        Path path = Path.of(value.isEmpty() ? "tx/journal" : value);
        return path.isAbsolute() ? path : plugin.getDataFolder().toPath().resolve(path);
    }
}
