package cc.wecraft.octant.api.animation;

import java.util.Objects;

/**
 * 时间线关键帧。
 *
 * <p>{@code tick} 是相对时间线起点的非负 tick；{@code value} 必须为有限数值；
 * {@code easing} 描述从上一关键帧过渡到本关键帧的缓动曲线（首个关键帧的缓动
 * 不参与插值，仅作占位）。</p>
 *
 * @param tick   相对起点 tick，{@code >= 0}
 * @param value  关键帧标量值，必须有限
 * @param easing 到达本关键帧所用的缓动
 */
public record AnimationKeyframe(long tick, double value, Easing easing) {

    public AnimationKeyframe {
        if (tick < 0L) {
            throw new IllegalArgumentException("keyframe tick must be >= 0, got " + tick);
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("keyframe value must be finite, got " + value);
        }
        easing = Objects.requireNonNull(easing, "easing");
    }

    /** 线性缓动快捷构造。 */
    public AnimationKeyframe(long tick, double value) {
        this(tick, value, Easing.LINEAR);
    }
}
