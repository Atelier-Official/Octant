package cc.wecraft.octant.api.animation;

import java.util.Locale;

/**
 * 粒子预设的几何形状。首版全部由服务端按点采样并派发原版粒子，不做客户端
 * 平滑插值：
 *
 * <ul>
 *   <li>{@link #POINT}：以中心点为基准的原版粒子散布（{@code radius} 为三轴
 *       散布半径，{@code count} 为粒子数，{@code speed} 为原版 extra 参数）；</li>
 *   <li>{@link #RING}：水平圆环，点均匀分布在半径 {@code radius} 的圆上，
 *       {@code y-offset} 为垂直偏移；</li>
 *   <li>{@link #HELIX}：上升螺旋，{@code count} 个点绕 {@code turns} 圈从
 *       {@code y-offset} 升至 {@code y-offset + height}；</li>
 *   <li>{@link #SPHERE}：球面均匀分布（黄金角螺旋），半径为 {@code radius}，
 *       {@code y-offset} 为球心垂直偏移。</li>
 * </ul>
 */
public enum ParticleShape {
    POINT,
    RING,
    HELIX,
    SPHERE;

    /** 配置与文档使用的短名，例如 {@code ring}。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * 解析形状短名（大小写不敏感）。
     *
     * @throws IllegalArgumentException 为空或未知形状
     */
    public static ParticleShape parse(String value) {
        String key = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            throw new IllegalArgumentException("particle shape must not be blank");
        }
        for (ParticleShape shape : values()) {
            if (shape.key().equals(key)) {
                return shape;
            }
        }
        throw new IllegalArgumentException("invalid particle shape: " + value
                + " (expected point/ring/helix/sphere)");
    }
}
