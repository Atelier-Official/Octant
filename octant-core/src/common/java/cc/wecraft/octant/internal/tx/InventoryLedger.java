package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.economy.EconomyService;
import cc.wecraft.octant.api.economy.EconomyTransaction;
import cc.wecraft.octant.api.item.ItemService;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.ResourceLine;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * 面向在线玩家的账本：背包快照 + 物品扣除 + 可选经济扣款。
 *
 * <p>与 craft 的 journal 不同，这里支持“部分保留”：失败时结算计划可以只退八成，
 * 剩下两成按消耗处理。为了不出现“退了一半再回滚又退一次”，结算计划只在
 * {@code commit} 时执行，{@code rollback} 永远恢复 begin 之前的快照。</p>
 *
 * <p>限制：背包快照只覆盖玩家物品栏与经验，不覆盖末影箱、仓库或第三方插件账本；
 * 这些需要业务自己接。所有方法要求主线程。</p>
 */
public final class InventoryLedger extends AbstractLedger {

    private final ItemService items;
    private final Supplier<EconomyService> economies;
    private final LedgerStore store;
    private final Logger logger;
    private final Map<UUID, Snapshot> snapshots = new ConcurrentHashMap<>();

    public InventoryLedger(ItemService items, Supplier<EconomyService> economies,
                           LedgerStore store, Logger logger) {
        this.items = Objects.requireNonNull(items, "items");
        this.economies = Objects.requireNonNull(economies, "economies");
        this.store = store;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    private EconomyService economy() {
        return economies.get();
    }

    @Override
    protected void freeze(UUID handleId, LedgerRequest request) {
        requireMainThread();
        Player player = onlinePlayer(request.holder());
        Snapshot snapshot = new Snapshot(cloneStacks(player.getInventory().getContents()),
                player.getTotalExperience(), player.getLevel(), player.getExp(), new ArrayList<>(),
                new LinkedHashSet<>());
        try {
            for (ResourceLine line : request.resources()) {
                if (line.isItem()) {
                    if (!items.take(request.holder(), line.item())) {
                        throw new TxException(TxReason.MISSING_ITEM, "missing item " + line.item().key()
                                + " x" + line.item().amount(), line.item().key(),
                                line.item().amount(), 0);
                    }
                    continue;
                }
                EconomyService economy = economy();
                if (economy == null || !economy.available()) {
                    throw new TxException(TxReason.INSUFFICIENT_FUNDS,
                            "economy backend is unavailable for " + line.coins() + " " + line.currency());
                }
                EconomyTransaction transaction = economy.withdraw(request.holder(), line.currency(),
                        line.coins(), "octant:tx:" + request.businessKey());
                if (!transaction.success()) {
                    throw new TxException(TxReason.INSUFFICIENT_FUNDS,
                            "withdraw failed: " + transaction.error());
                }
                snapshot.withdrawnCoins().add(line);
            }
        } catch (RuntimeException error) {
            restoreSnapshot(player, snapshot);
            throw error;
        }
        snapshots.put(handleId, snapshot);
        if (store != null) {
            store.write(handleId, request, snapshot.inventory(),
                    snapshot.totalExperience(), snapshot.level(), snapshot.exp(),
                    snapshot.withdrawnCoins());
        }
    }

    @Override
    protected void release(UUID handleId, LedgerRequest request, SettlementPlan plan) {
        requireMainThread();
        Player player = onlinePlayer(request.holder());
        List<ResourceLine> lines = request.resources();
        Snapshot snapshot = snapshots.get(handleId);
        Set<Integer> releasedIndexes = new LinkedHashSet<>();
        if (snapshot != null) {
            releasedIndexes.addAll(snapshot.releasedIndexes());
        }
        if (store != null) {
            releasedIndexes.addAll(store.releaseProgress(handleId));
        }
        for (int index = 0; index < lines.size(); index++) {
            if (releasedIndexes.contains(index)) {
                continue;
            }
            ResourceLine released = lines.get(index).scaled(1 - plan.keepRatio(index));
            if (released != null) {
                if (released.isItem()) {
                    if (!items.give(request.holder(), released.item())) {
                        throw new TxException(TxReason.RELEASE_FAILED, "cannot give " + released.item().key()
                                + " x" + released.item().amount());
                    }
                } else {
                    EconomyService economy = economy();
                    if (economy == null || !economy.available()) {
                        logger.warning("tx: economy unavailable while releasing " + released.coins()
                                + " " + released.currency() + " to " + player.getName());
                    } else {
                        EconomyTransaction transaction = economy.deposit(request.holder(), released.currency(),
                                released.coins(), "octant:tx:refund:" + request.businessKey());
                        if (!transaction.success()) {
                            throw new TxException(TxReason.RELEASE_FAILED,
                                    "deposit failed: " + transaction.error());
                        }
                    }
                }
            }
            // 只有本行真正完成（或按空行跳过）后才推进台账；失败时保留已成功行，
            // 下一次 commit 从这里继续，不会重复发已发过的物品/金币。
            releasedIndexes.add(index);
            if (snapshot != null) {
                snapshot.releasedIndexes().add(index);
            }
            if (store != null) {
                store.markReleased(handleId, index);
            }
        }
        snapshots.remove(handleId);
        if (store != null) {
            store.delete(handleId);
        }
    }

    @Override
    protected void restore(UUID handleId, LedgerRequest request) {
        requireMainThread();
        Snapshot snapshot = snapshots.remove(handleId);
        if (snapshot == null && store != null) {
            snapshot = store.read(handleId)
                    .map(entry -> new Snapshot(entry.inventory(), entry.totalExperience(),
                            entry.level(), entry.exp(), entry.coins(),
                            new LinkedHashSet<>(entry.releasedIndexes())))
                    .orElse(null);
        }
        if (store != null) {
            store.delete(handleId);
        }
        Player player = onlinePlayer(request.holder());
        if (snapshot == null) {
            logger.warning("tx: no snapshot for ledger " + handleId + ", rollback skipped");
            return;
        }
        restoreSnapshot(player, snapshot);
    }

    @Override
    protected void onState(UUID handleId, cc.wecraft.octant.api.tx.LedgerState state,
                           SettlementPlan plan) {
        if (store != null && state == cc.wecraft.octant.api.tx.LedgerState.SETTLED) {
            store.updateState(handleId, state, plan);
        }
    }

    @Override
    protected cc.wecraft.octant.api.tx.LedgerSnapshot persisted(UUID handleId) {
        if (store == null) {
            return null;
        }
        return store.read(handleId).map(LedgerStore.Snapshot::ledger).orElse(null);
    }

    @Override
    protected java.util.List<cc.wecraft.octant.api.tx.LedgerSnapshot> persistedPending(UUID holder) {
        if (store == null) {
            return java.util.List.of();
        }
        return store.pending(holder).stream().map(LedgerStore.Snapshot::ledger).toList();
    }

    @Override
    protected cc.wecraft.octant.api.tx.LedgerSnapshot persistedByBusinessKey(UUID holder,
                                                                            String businessKey) {
        if (store == null) {
            return null;
        }
        return store.findByBusinessKey(holder, businessKey)
                .map(LedgerStore.Snapshot::ledger).orElse(null);
    }

    /**
     * 登录时恢复崩溃残留的账本快照：背包、经验、已扣金币，然后删除文件。
     * 返回恢复条数；没有持久化目录时返回 0。
     */
    public int recover(Player player) {
        if (store == null) {
            return 0;
        }
        requireMainThread();
        int recovered = 0;
        for (LedgerStore.Snapshot snapshot : store.pending(player.getUniqueId())) {
            player.getInventory().setContents(cloneStacks(snapshot.inventory()));
            player.setTotalExperience(snapshot.totalExperience());
            player.setLevel(snapshot.level());
            player.setExp(snapshot.exp());
            EconomyService economy = economy();
            for (ResourceLine line : snapshot.coins()) {
                if (economy == null || !economy.available()) {
                    logger.warning("tx: economy unavailable while recovering ledger " + snapshot.handleId());
                    break;
                }
                EconomyTransaction transaction = economy.deposit(player.getUniqueId(), line.currency(),
                        line.coins(), "octant:tx:recover");
                if (!transaction.success()) {
                    logger.warning("tx: recovery deposit failed: " + transaction.error());
                }
            }
            store.delete(snapshot.handleId());
            recovered++;
        }
        if (recovered > 0) {
            logger.info("tx: recovered " + recovered + " ledger snapshot(s) for " + player.getName());
        }
        return recovered;
    }

    private void restoreSnapshot(Player player, Snapshot snapshot) {
        player.getInventory().setContents(cloneStacks(snapshot.inventory()));
        player.setTotalExperience(snapshot.totalExperience());
        player.setLevel(snapshot.level());
        player.setExp(snapshot.exp());
        EconomyService economy = economy();
        if (economy == null || !economy.available()) {
            if (!snapshot.withdrawnCoins().isEmpty()) {
                logger.warning("tx: economy unavailable while refunding "
                        + snapshot.withdrawnCoins().size() + " coin line(s) to " + player.getName());
            }
            return;
        }
        for (ResourceLine line : snapshot.withdrawnCoins()) {
            EconomyTransaction transaction = economy.deposit(player.getUniqueId(), line.currency(),
                    line.coins(), "octant:tx:rollback");
            if (!transaction.success()) {
                logger.warning("tx: rollback deposit failed for " + player.getName() + ": "
                        + transaction.error());
            }
        }
    }

    private static Player onlinePlayer(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            throw new TxException(TxReason.OFFLINE, "player is offline: " + playerId);
        }
        return player;
    }

    private static ItemStack[] cloneStacks(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int index = 0; index < source.length; index++) {
            copy[index] = source[index] == null ? null : source[index].clone();
        }
        return copy;
    }

    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new TxException(TxReason.UNSUPPORTED, "tx ledger must run on the main thread");
        }
    }

    private record Snapshot(ItemStack[] inventory, int totalExperience, int level, float exp,
                            List<ResourceLine> withdrawnCoins, Set<Integer> releasedIndexes) {
    }
}
