package cc.wecraft.octant.api.item;

import java.util.Objects;

/**
 * 一次物品发放的回执：请求数量、实际入包数量与掉落数量。
 *
 * <p>{@code delivered + dropped} 应等于 {@code ref.amount()} 时视为成功；
 * 玩家离线、物品构建失败等拒绝路径两项均为 0。背包满时剩余部分掉落在
 * 玩家脚下，因此 {@code dropped > 0} 不代表失败。</p>
 *
 * @param ref       原始请求
 * @param delivered 进入背包的数量
 * @param dropped   掉落在玩家脚下的数量
 * @param success   是否完成了整单发放
 */
public record GiveResult(ItemRef ref, int delivered, int dropped, boolean success) {

    public GiveResult {
        ref = Objects.requireNonNull(ref, "ref");
        if (delivered < 0 || dropped < 0) {
            throw new IllegalArgumentException("delivered/dropped must not be negative");
        }
        if (delivered + dropped > ref.amount()) {
            throw new IllegalArgumentException("delivered + dropped exceeds requested amount");
        }
        if (success && delivered + dropped != ref.amount()) {
            throw new IllegalArgumentException("successful result must account for the full amount");
        }
    }

    /** 整单成功入包。 */
    public static GiveResult delivered(ItemRef ref) {
        return new GiveResult(ref, ref.amount(), 0, true);
    }

    /** 拒绝发放：离线、来源不可用或构建失败。 */
    public static GiveResult failed(ItemRef ref) {
        return new GiveResult(ref, 0, 0, false);
    }

    /** 按实际入包/掉落数量生成回执；两项之和必须覆盖整单。 */
    public static GiveResult of(ItemRef ref, int delivered, int dropped) {
        return new GiveResult(ref, delivered, dropped, true);
    }

    /** 未发放数量；成功时为 0。 */
    public int missing() {
        return ref.amount() - delivered - dropped;
    }
}
