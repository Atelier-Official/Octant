package cc.wecraft.octant.api.animation;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 粒子预设的单个参数 schema。
 *
 * <p>参数名只允许小写字母、数字、下划线与短横线且以字母开头；{@code defaultValue}
 * 以字符串保存，但必须能按 {@code kind} 解析且落在 {@code [min, max]}（数值类）
 * 或符合粒子键名规则（{@link ParticleParameterKind#PARTICLE}）。粒子类参数的
 * {@code min}/{@code max} 归一化为 0。</p>
 *
 * @param name         参数名
 * @param kind         参数类型
 * @param defaultValue 默认值字符串
 * @param min          数值类最小值；粒子类为 0
 * @param max          数值类最大值；粒子类为 0
 */
public record ParticleParameter(
        String name,
        ParticleParameterKind kind,
        String defaultValue,
        double min,
        double max
) {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern PARTICLE_KEY = Pattern.compile("[a-z0-9_]+");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)");

    public ParticleParameter {
        name = Objects.requireNonNull(name, "name").trim();
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid parameter name: " + name);
        }
        kind = Objects.requireNonNull(kind, "kind");
        defaultValue = Objects.requireNonNull(defaultValue, "defaultValue").trim();
        if (defaultValue.isEmpty()) {
            throw new IllegalArgumentException("parameter " + name + " defaultValue must not be blank");
        }
        if (kind == ParticleParameterKind.PARTICLE) {
            if (!PARTICLE_KEY.matcher(defaultValue).matches()) {
                throw new IllegalArgumentException(
                        "parameter " + name + " default is not a particle key: " + defaultValue);
            }
            min = 0.0D;
            max = 0.0D;
        } else {
            if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
                throw new IllegalArgumentException(
                        "parameter " + name + " has invalid range " + min + ".." + max);
            }
            if (!NUMBER.matcher(defaultValue).matches()) {
                throw new IllegalArgumentException(
                        "parameter " + name + " default is not numeric: " + defaultValue);
            }
            double parsed = Double.parseDouble(defaultValue);
            if (!Double.isFinite(parsed) || parsed < min || parsed > max) {
                throw new IllegalArgumentException(
                        "parameter " + name + " default " + defaultValue + " is outside " + min + ".." + max);
            }
            if (kind == ParticleParameterKind.INTEGER && parsed != Math.rint(parsed)) {
                throw new IllegalArgumentException(
                        "parameter " + name + " default must be an integer: " + defaultValue);
            }
        }
    }
}
