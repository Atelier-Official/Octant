package cc.wecraft.octant.api.animation;

/**
 * 动画帧监听器。
 *
 * <p>由 {@link AnimationService#play} 传入；首次回调在 {@code play()} 调用线程
 * 同步触发（第 0 帧），后续每 tick 由 Octant 调度器在主线程触发一帧，直到非循环
 * 时间线到达时长（最后回调的样本 {@code finished=true}）或播放被停止。循环
 * 时间线不会自动结束，需调用方停止或由同作用域更高优先级/替换策略抢占。</p>
 *
 * <p>监听器应保持轻量并自行捕获业务异常，避免阻塞主线程调度。</p>
 */
@FunctionalInterface
public interface AnimationListener {

    /**
     * 收到一帧采样。
     *
     * @param handle 当前播放句柄
     * @param sample 本帧归一化采样
     */
    void onFrame(AnimationHandle handle, AnimationSample sample);
}
