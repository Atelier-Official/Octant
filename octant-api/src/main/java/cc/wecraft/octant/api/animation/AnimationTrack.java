package cc.wecraft.octant.api.animation;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一条标量轨道：同一通道名下的有序关键帧序列。
 *
 * <p>轨道名只允许小写字母、数字、下划线与短横线，且以字母开头；关键帧按
 * {@code tick} 严格递增（不允许同 tick 重复定义）。采样规则：</p>
 * <ul>
 *   <li>采样点位于首个关键帧之前（或正好在首个关键帧）：取首帧值；</li>
 *   <li>采样点位于末个关键帧之后（或正好在末个关键帧）：取末帧值；</li>
 *   <li>两帧之间：按目标关键帧的 {@link AnimationKeyframe#easing()} 对线性进度
 *       缓动后做线性插值；正好落在关键帧 tick 上时结果就是该关键帧值。</li>
 * </ul>
 *
 * @param name      轨道名
 * @param keyframes 至少一个、按 tick 严格递增的关键帧
 */
public record AnimationTrack(String name, List<AnimationKeyframe> keyframes) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    public AnimationTrack {
        name = Objects.requireNonNull(name, "name").trim();
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid track name: " + name);
        }
        keyframes = List.copyOf(Objects.requireNonNull(keyframes, "keyframes"));
        if (keyframes.isEmpty()) {
            throw new IllegalArgumentException("track " + name + " must contain at least one keyframe");
        }
        long previous = -1L;
        for (AnimationKeyframe keyframe : keyframes) {
            Objects.requireNonNull(keyframe, "keyframe");
            if (keyframe.tick() <= previous) {
                throw new IllegalArgumentException("track " + name
                        + " keyframes must have strictly increasing ticks, got "
                        + keyframe.tick() + " after " + previous);
            }
            previous = keyframe.tick();
        }
    }

    /** 首个关键帧 tick。 */
    public long startTick() {
        return keyframes.get(0).tick();
    }

    /** 末个关键帧 tick。 */
    public long endTick() {
        return keyframes.get(keyframes.size() - 1).tick();
    }

    /**
     * 在给定 tick 上求值（负 tick 按 0 处理，首帧之前取首帧值）。
     */
    public double sample(long tick) {
        long at = Math.max(0L, tick);
        AnimationKeyframe first = keyframes.get(0);
        if (at <= first.tick()) {
            return first.value();
        }
        AnimationKeyframe last = keyframes.get(keyframes.size() - 1);
        if (at >= last.tick()) {
            return last.value();
        }
        for (int index = 1; index < keyframes.size(); index++) {
            AnimationKeyframe next = keyframes.get(index);
            if (at <= next.tick()) {
                AnimationKeyframe previous = keyframes.get(index - 1);
                double span = (double) (next.tick() - previous.tick());
                double progress = (double) (at - previous.tick()) / span;
                double eased = next.easing().apply(progress);
                return previous.value() + (next.value() - previous.value()) * eased;
            }
        }
        return last.value();
    }
}
