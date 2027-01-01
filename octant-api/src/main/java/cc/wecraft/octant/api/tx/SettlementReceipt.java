package cc.wecraft.octant.api.tx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一次结算/提交/回滚的回执，供业务做幂等发奖与对账。
 *
 * <p>{@code keptLines} 是被消耗、不再返还的资源；{@code releasedLines} 是本次实际退回的资源
 * （物品按行向下取整后的结果）。{@code refundedCoins} 按币种汇总退回金额，便于与经济日志核对。</p>
 *
 * @param keptLines     保留（消耗）的资源行
 * @param releasedLines 释放（退回）的资源行
 * @param refundedCoins 按币种汇总的退回金额
 * @param settledAt     回执生成时间，epoch 毫秒
 * @param planHash      结算计划的稳定摘要，用于比对两次调用是否为同一计划
 */
public record SettlementReceipt(List<ResourceLine> keptLines, List<ResourceLine> releasedLines,
                                Map<String, Double> refundedCoins, long settledAt, String planHash) {

    public SettlementReceipt {
        keptLines = List.copyOf(Objects.requireNonNull(keptLines, "keptLines"));
        releasedLines = List.copyOf(Objects.requireNonNull(releasedLines, "releasedLines"));
        Map<String, Double> coins = new LinkedHashMap<>();
        Objects.requireNonNull(refundedCoins, "refundedCoins")
                .forEach((currency, amount) -> coins.put(currency, amount));
        refundedCoins = Map.copyOf(coins);
        planHash = Objects.requireNonNullElse(planHash, "");
    }

    /** 由计划与原始资源生成回执；不执行任何资源操作。 */
    public static SettlementReceipt of(LedgerRequest request, SettlementPlan plan, String planHash) {
        List<ResourceLine> kept = new ArrayList<>();
        List<ResourceLine> released = new ArrayList<>();
        Map<String, Double> coins = new LinkedHashMap<>();
        List<ResourceLine> lines = request.resources();
        for (int index = 0; index < lines.size(); index++) {
            double ratio = plan.keepRatio(index);
            ResourceLine keptLine = lines.get(index).scaled(ratio);
            if (keptLine != null) {
                kept.add(keptLine);
            }
            ResourceLine releasedLine = lines.get(index).scaled(1 - ratio);
            if (releasedLine != null) {
                released.add(releasedLine);
                if (!releasedLine.isItem()) {
                    coins.merge(releasedLine.currency(), releasedLine.coins(), Double::sum);
                }
            }
        }
        return new SettlementReceipt(kept, released, coins, System.currentTimeMillis(), planHash);
    }

    /** 回滚回执：全部资源视为释放。 */
    public static SettlementReceipt rollbackOf(LedgerRequest request) {
        return of(request, SettlementPlan.releaseAll(request), "rollback");
    }
}
