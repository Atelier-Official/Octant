package cc.wecraft.octant.api.animation;

import java.util.UUID;

/**
 * 一次动画播放的句柄。
 *
 * <p>句柄由 {@link AnimationService#play} 创建；播放结束（非循环时间线到达
 * 时长）、被更高优先级/替换策略抢占、被 {@link #stop()} 停止或模块关闭后
 * {@link #active()} 变为 {@code false}，且 {@link #stop()} 之后重复调用返回
 * {@code false}。实现不持有 Bukkit 对象，可在日志与诊断中安全传递。</p>
 */
public interface AnimationHandle {

    /** 本次播放的唯一 ID。 */
    UUID id();

    /** 对应的时间线定义 ID。 */
    String definitionId();

    /** 冲突作用域键（例如玩家 UUID 字符串或 {@code global}）。 */
    String scopeKey();

    /** 本次播放使用的优先级（覆盖定义默认优先级时以本值为准）。 */
    int priority();

    /** 自播放开始累计经过的 tick；初始帧为 0，之后每 tick 加 1。 */
    long elapsedTicks();

    /** 当前是否仍在播放。 */
    boolean active();

    /** 主动停止播放；首次停止返回 {@code true}，已结束或已停止返回 {@code false}。 */
    boolean stop();
}
