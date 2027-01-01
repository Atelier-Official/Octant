package cc.wecraft.octant.api.action;

import java.util.UUID;

/**
 * 可选能量提供者。
 *
 * <p>action 模块本身不保存能量；业务层（Veyra/stat）实现这个接口并注册到
 * {@code ServiceRegistry} 后，带 {@code cost.energy} 的技能会在执行前查询
 * 余量，并在通过目标/冷却检查后扣减。未注册时退回
 * {@link ActionContext#variables()} 中的 {@code energy} 值；两者都没有则视为
 * 未接入能量层，不拦截。</p>
 *
 * <p>实现必须在主线程调用；{@link #consume(UUID, int)} 必须原子地完成
 * “检查 + 扣减”，返回 false 表示余量不足或扣减失败。</p>
 */
public interface ActionEnergyProvider {

    /** 当前可用能量，可能是小数；不足时执行器返回 {@link ActionFailure#ENERGY}。 */
    double available(UUID casterId);

    /** 扣除指定正整数能量；成功返回 true。 */
    boolean consume(UUID casterId, int amount);
}
