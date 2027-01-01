package cc.wecraft.octant.api.tx;

import java.util.Optional;

/**
 * 跨重启幂等标记：用于「已发奖」这类不能重复执行的动作。
 *
 * <p>{@link #claim} 是原子占位：首次返回 {@code true}，同一键在过期前再次调用返回
 * {@code false}。发奖成功后调用 {@link #markDone} 把记录固定为已完成；失败需要重试时
 * 调用 {@link #release} 主动释放。实现需主线程调用并持久化到磁盘。</p>
 */
public interface IdempotencyService {

    /**
     * 尝试认领；首次成功返回 {@code true}，已认领且未过期返回 {@code false}。
     *
     * @param ttlMillis 认领租期；{@code <= 0} 表示不自动过期
     */
    boolean claim(String scope, String key, long ttlMillis);

    /** 标记为已完成；不改变已有记录的业务键。 */
    void markDone(String scope, String key);

    /** 释放记录；只影响该作用域与键。 */
    void release(String scope, String key);

    /** 查询记录；已过期的 {@code CLAIMED} 视为不存在。 */
    Optional<Claim> find(String scope, String key);

    /** 当前记录数。 */
    int size();

    /**
     * 清理过期／超期的幂等记录。
     *
     * <p>总是清理已经过期的 {@code CLAIMED}；对 {@code DONE}，当
     * {@code doneRetentionMillis > 0} 时清理 {@code claimedAt <= now - doneRetentionMillis}
     * 的记录。{@code doneRetentionMillis <= 0} 表示不保留 {@code DONE}，立即清理。</p>
     *
     * @param scope             只清理该作用域；{@code null} 或空串表示所有作用域
     * @param doneRetentionMillis {@code DONE} 记录的保留时长，单位毫秒
     * @return 本次清理的记录数
     */
    int purge(String scope, long doneRetentionMillis);
}
