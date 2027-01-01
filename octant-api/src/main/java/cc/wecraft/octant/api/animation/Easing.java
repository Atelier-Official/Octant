package cc.wecraft.octant.api.animation;

import java.util.Locale;

/**
 * 关键帧缓动函数。
 *
 * <p>输入 {@code t} 会先钳制到 {@code [0, 1]}（{@code NaN} 视为 0），输出同样
 * 落在 {@code [0, 1]}，保证关键帧插值不会越界。各函数定义如下：</p>
 * <ul>
 *   <li>{@link #LINEAR}：{@code t}</li>
 *   <li>{@link #STEP}：{@code t < 1} 时为 0，{@code t == 1} 时为 1</li>
 *   <li>{@link #EASE_IN}：{@code t²}</li>
 *   <li>{@link #EASE_OUT}：{@code 1 - (1 - t)²}</li>
 *   <li>{@link #EASE_IN_OUT}：{@code t < 0.5 ? 2t² : 1 - (-2t + 2)² / 2}</li>
 * </ul>
 */
public enum Easing {
    LINEAR,
    STEP,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT;

    /**
     * 对归一化进度应用缓动。
     *
     * @param t 进度，超出 {@code [0, 1]} 时钳制；{@code NaN} 视为 0
     * @return 缓动后的进度，始终在 {@code [0, 1]}
     */
    public double apply(double t) {
        double u = Double.isNaN(t) ? 0.0D : Math.max(0.0D, Math.min(1.0D, t));
        return switch (this) {
            case LINEAR -> u;
            case STEP -> u >= 1.0D ? 1.0D : 0.0D;
            case EASE_IN -> u * u;
            case EASE_OUT -> 1.0D - (1.0D - u) * (1.0D - u);
            case EASE_IN_OUT -> u < 0.5D
                    ? 2.0D * u * u
                    : 1.0D - Math.pow(-2.0D * u + 2.0D, 2.0D) / 2.0D;
        };
    }

    /** 配置与文档使用的短名，例如 {@code ease-in-out}。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * 解析短名（大小写不敏感，下划线等价于短横线）。
     *
     * @throws IllegalArgumentException 名称为空或不在枚举内
     */
    public static Easing parse(String value) {
        String key = value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (key.isEmpty()) {
            throw new IllegalArgumentException("easing must not be blank");
        }
        for (Easing easing : values()) {
            if (easing.key().equals(key)) {
                return easing;
            }
        }
        throw new IllegalArgumentException("invalid easing: " + value
                + " (expected linear/step/ease-in/ease-out/ease-in-out)");
    }
}
