package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.ResourceLine;
import cc.wecraft.octant.api.tx.SettlementPlan;
import cc.wecraft.octant.api.tx.TxException;
import cc.wecraft.octant.api.tx.TxReason;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 纯内存账本：按“持有者 + 资源键”记余额，不碰 Bukkit 与世界。
 *
 * <p>用途有两个：探针在没有玩家的情况下验证状态机与部分结算；单元测试直接
 * 断言余额变化。生产环境请用 {@link InventoryLedger}，因为它真的扣背包。</p>
 */
public final class MemoryLedger extends AbstractLedger {

    private final Map<String, Double> balances = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Integer>> released = new ConcurrentHashMap<>();
    private volatile int failReleaseOnceAt = -1;

    /** 预置余额，供探针使用。 */
    public MemoryLedger seed(UUID holder, String resourceKey, double amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount must not be negative");
        }
        balances.put(key(holder, resourceKey.toLowerCase(Locale.ROOT)), amount);
        return this;
    }

    /** 让下一次 release 在指定行抛出一次 RELEASE_FAILED，用于断言续跑不重复发放。 */
    public MemoryLedger failReleaseOnceAt(int index) {
        this.failReleaseOnceAt = index;
        return this;
    }

    public double balance(UUID holder, String resourceKey) {
        return balances.getOrDefault(key(holder, resourceKey.toLowerCase(Locale.ROOT)), 0.0);
    }

    @Override
    protected void freeze(UUID handleId, LedgerRequest request) {
        List<ResourceLine> lines = request.resources();
        for (ResourceLine line : lines) {
            String key = key(request.holder(), resourceKey(line));
            double available = balances.getOrDefault(key, 0.0);
            double required = required(line);
            if (available + 1e-9 < required) {
                TxReason reason = line.isItem() ? TxReason.MISSING_ITEM : TxReason.INSUFFICIENT_FUNDS;
                throw new TxException(reason, "not enough " + resourceKey(line) + ": need "
                        + required + ", have " + available);
            }
        }
        for (ResourceLine line : lines) {
            String key = key(request.holder(), resourceKey(line));
            balances.merge(key, -required(line), Double::sum);
        }
    }

    @Override
    protected void release(UUID handleId, LedgerRequest request, SettlementPlan plan) {
        List<ResourceLine> lines = request.resources();
        Set<Integer> done = released.computeIfAbsent(handleId, ignored -> new LinkedHashSet<>());
        for (int index = 0; index < lines.size(); index++) {
            if (done.contains(index)) {
                continue;
            }
            if (failReleaseOnceAt == index) {
                failReleaseOnceAt = -1;
                throw new TxException(TxReason.RELEASE_FAILED, "probe release failure at line " + index);
            }
            ResourceLine line = lines.get(index).scaled(1 - plan.keepRatio(index));
            if (line != null) {
                balances.merge(key(request.holder(), resourceKey(line)), required(line), Double::sum);
            }
            done.add(index);
        }
        released.remove(handleId);
    }

    @Override
    protected void restore(UUID handleId, LedgerRequest request) {
        released.remove(handleId);
        for (ResourceLine line : request.resources()) {
            balances.merge(key(request.holder(), resourceKey(line)), required(line), Double::sum);
        }
    }

    private static String key(UUID holder, String resourceKey) {
        return holder + "|" + resourceKey;
    }

    private static String resourceKey(ResourceLine line) {
        return line.isItem() ? "item:" + line.item().key() : "coin:" + line.currency();
    }

    private static double required(ResourceLine line) {
        return line.isItem() ? line.item().amount() : line.coins();
    }
}
