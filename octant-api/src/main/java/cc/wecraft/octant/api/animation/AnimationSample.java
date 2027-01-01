package cc.wecraft.octant.api.animation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 时间线在某个 tick 上的求值结果。
 *
 * <p>{@code tick} 是归一化后的采样 tick：非循环时间线追尾时等于时长，
 * 循环时间线按 {@code tick % durationTicks} 回绕到 {@code [0, duration)}；
 * {@code finished} 仅对非循环时间线在 {@code tick >= durationTicks} 时为
 * {@code true}。{@code values} 保存每条轨道的名到值的只读映射，顺序与定义一致。</p>
 *
 * @param definitionId 时间线 ID
 * @param tick         归一化后的采样 tick
 * @param finished     非循环时间线是否已结束
 * @param values       轨道名到采样值的只读映射
 */
public record AnimationSample(
        String definitionId,
        long tick,
        boolean finished,
        Map<String, Double> values
) {

    public AnimationSample {
        definitionId = Objects.requireNonNull(definitionId, "definitionId");
        if (tick < 0L) {
            throw new IllegalArgumentException("sample tick must be >= 0, got " + tick);
        }
        Map<String, Double> copy = new LinkedHashMap<>();
        Objects.requireNonNull(values, "values").forEach((name, value) -> {
            copy.put(Objects.requireNonNull(name, "track name"),
                    Objects.requireNonNull(value, "track value"));
        });
        values = Collections.unmodifiableMap(copy);
    }
}
