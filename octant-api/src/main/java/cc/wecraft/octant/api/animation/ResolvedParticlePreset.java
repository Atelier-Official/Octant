package cc.wecraft.octant.api.animation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 解析并校验参数后的粒子预设快照。
 *
 * <p>{@code particle} 为规范化后的小写原版粒子键名（例如 {@code flame}）；
 * {@code numbers} 包含全部数值参数（{@code count}、{@code speed} 以及形状
 * 相关的 {@code radius}/{@code height}/{@code turns}/{@code y-offset}），
 * 缺省形状不使用的参数时读取方法返回 0。粒子键名是否为当前服务端可识别的
 * Bukkit {@code Particle} 由实际执行方（action 阶段/探针）负责二次校验。</p>
 *
 * @param presetId 规范化预设 ID
 * @param shape    形状
 * @param particle 粒子键名（小写 snake_case）
 * @param numbers  数值参数只读映射
 */
public record ResolvedParticlePreset(
        String presetId,
        ParticleShape shape,
        String particle,
        Map<String, Double> numbers
) {

    private static final Pattern PARTICLE_KEY = Pattern.compile("[a-z0-9_]+");

    public ResolvedParticlePreset {
        presetId = Objects.requireNonNull(presetId, "presetId");
        shape = Objects.requireNonNull(shape, "shape");
        particle = Objects.requireNonNull(particle, "particle").trim();
        if (!PARTICLE_KEY.matcher(particle).matches()) {
            throw new IllegalArgumentException("invalid particle key: " + particle);
        }
        Map<String, Double> copy = new LinkedHashMap<>();
        Objects.requireNonNull(numbers, "numbers").forEach((name, value) -> {
            String key = Objects.requireNonNull(name, "parameter name");
            Double number = Objects.requireNonNull(value, "parameter value");
            if (!Double.isFinite(number)) {
                throw new IllegalArgumentException("parameter " + key + " must be finite");
            }
            copy.put(key, number);
        });
        numbers = Collections.unmodifiableMap(copy);
    }

    /** 粒子数量（四舍五入到整数，解析时已保证为整数）。 */
    public int count() {
        return (int) Math.round(numbers.getOrDefault("count", 0.0D));
    }

    /** 半径；形状不使用该参数时为 0。 */
    public double radius() {
        return numbers.getOrDefault("radius", 0.0D);
    }

    /** 螺旋高度；非 helix 为 0。 */
    public double height() {
        return numbers.getOrDefault("height", 0.0D);
    }

    /** 螺旋圈数；非 helix 为 0。 */
    public double turns() {
        return numbers.getOrDefault("turns", 0.0D);
    }

    /** 垂直偏移；未声明时为 0。 */
    public double yOffset() {
        return numbers.getOrDefault("y-offset", 0.0D);
    }

    /** 原版粒子 extra/speed 参数。 */
    public double speed() {
        return numbers.getOrDefault("speed", 0.0D);
    }
}
