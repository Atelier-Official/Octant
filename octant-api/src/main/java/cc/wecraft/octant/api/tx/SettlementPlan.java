package cc.wecraft.octant.api.tx;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 结算计划：每条资源保留多少、释放多少。
 *
 * <p>比例与 {@link LedgerRequest#resources()} 的顺序一一对应。{@code 1.0} 表示全部保留
 * （消耗掉），{@code 0.0} 表示全部释放（退给持有者）。部分保留正是炼制失败
 * “退八成材料、扣两成”这类语义需要的表达能力，三态结算做不到。</p>
 */
public record SettlementPlan(List<Double> keepRatios) {

    public SettlementPlan {
        keepRatios = List.copyOf(Objects.requireNonNull(keepRatios, "keepRatios"));
        for (double ratio : keepRatios) {
            if (ratio < 0 || ratio > 1) {
                throw new IllegalArgumentException("keep ratio must be within [0,1]: " + ratio);
            }
        }
    }

    /** 全部保留：正常成功。 */
    public static SettlementPlan keepAll(LedgerRequest request) {
        return new SettlementPlan(Collections.nCopies(request.size(), 1.0));
    }

    /** 全部释放：全额退还。 */
    public static SettlementPlan releaseAll(LedgerRequest request) {
        return new SettlementPlan(Collections.nCopies(request.size(), 0.0));
    }

    /** 统一比例保留，例如 {@code 0.2} 表示扣两成、退八成。 */
    public static SettlementPlan ratio(LedgerRequest request, double keepRatio) {
        return new SettlementPlan(Collections.nCopies(request.size(), keepRatio));
    }

    public int size() {
        return keepRatios.size();
    }

    public double keepRatio(int index) {
        return keepRatios.get(index);
    }
}
