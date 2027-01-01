package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.stat.StatKey;

import java.util.Map;

/**
 * 持久化快照：只保存属性基础值。
 *
 * <p>修饰符来自装备、Buff、宝石等运行时来源，重登后由业务重新施加；
 * 把修饰符一起落盘会导致同一加成在下次进入时叠加两次。因此持久化边界
 * 刻意只包含 base，容器启动时的 modifiers 为空。</p>
 */
record StatState(Map<StatKey, Double> bases) {

    static final StatState EMPTY = new StatState(Map.of());

    StatState {
        bases = Map.copyOf(bases);
        for (Map.Entry<StatKey, Double> entry : bases.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null
                    || !Double.isFinite(entry.getValue())) {
                throw new IllegalArgumentException("stat state contains invalid entry: " + entry);
            }
        }
    }
}
