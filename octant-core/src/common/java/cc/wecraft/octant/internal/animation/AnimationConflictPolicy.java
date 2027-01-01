package cc.wecraft.octant.internal.animation;

import java.util.Locale;

/**
 * 同作用域、同优先级播放冲突策略。
 *
 * <ul>
 *   <li>{@link #REPLACE}：新播放替换旧播放（默认）；</li>
 *   <li>{@link #IGNORE}：保留旧播放并拒绝新播放。</li>
 * </ul>
 * 更高优先级始终抢占旧播放，更低优先级始终被拒绝，不受本策略影响。
 */
public enum AnimationConflictPolicy {
    REPLACE,
    IGNORE;

    /** 配置键名（小写）。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * 解析配置值（大小写不敏感）。
     *
     * @throws IllegalArgumentException 为空或未知策略
     */
    public static AnimationConflictPolicy parse(String value) {
        String key = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            throw new IllegalArgumentException("conflict-policy must not be blank");
        }
        for (AnimationConflictPolicy policy : values()) {
            if (policy.key().equals(key)) {
                return policy;
            }
        }
        throw new IllegalArgumentException("invalid conflict-policy: " + value
                + " (expected replace/ignore)");
    }
}
