package cc.wecraft.octant.api.tx;

import cc.wecraft.octant.api.item.ItemRef;

import java.util.Objects;

/**
 * 事务资源线：一件物品，或一笔金额，不两者兼有。
 *
 * <p>这是 {@code tx} 对“资源”的唯一描述。它不关心资源来自配方、商店还是修理，
 * 也不关心业务为什么要扣。物品用 {@link ItemRef} 表达，金额用 {@code coins + currency}
 * 表达；两者互斥，避免出现“0 个物品 + 0 元”的空行。</p>
 *
 * @param item     物品引用；金额行时为 {@code null}
 * @param coins    金额；物品行时为 0
 * @param currency 币种；物品行时为空串
 */
public record ResourceLine(ItemRef item, double coins, String currency) {

    public ResourceLine {
        if (item != null) {
            coins = 0;
            currency = "";
        } else {
            if (!(coins > 0)) {
                throw new IllegalArgumentException("coin line must be positive");
            }
            currency = Objects.requireNonNullElse(currency, "").trim();
            if (currency.isEmpty()) {
                currency = "default";
            }
        }
    }

    /** 物品行。 */
    public static ResourceLine item(ItemRef item) {
        return new ResourceLine(Objects.requireNonNull(item, "item"), 0, "");
    }

    /** 金额行，币种留空表示后端默认币种。 */
    public static ResourceLine coins(double amount) {
        return new ResourceLine(null, amount, "");
    }

    /** 指定币种的金额行。 */
    public static ResourceLine coins(double amount, String currency) {
        return new ResourceLine(null, amount, currency);
    }

    public boolean isItem() {
        return item != null;
    }

    /**
     * 按比例取这一行的数量，用于“保留一部分、释放其余”。
     *
     * <p>物品向下取整，金额保留两位小数；比例必须在 {@code [0,1]}。</p>
     */
    public ResourceLine scaled(double ratio) {
        if (ratio < 0 || ratio > 1) {
            throw new IllegalArgumentException("ratio must be within [0,1]");
        }
        if (item != null) {
            int amount = (int) Math.floor(item.amount() * ratio + 1e-9);
            return amount <= 0 ? null : ResourceLine.item(item.withAmount(amount));
        }
        double amount = Math.floor(coins * ratio * 100 + 1e-9) / 100;
        return amount <= 0 ? null : new ResourceLine(null, amount, currency);
    }
}
