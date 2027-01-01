package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ParticleShape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@code modules/animation.yml} 的解析与校验结果。
 *
 * <p>限额、冲突策略与自定义粒子预设都在这里严格校验；任一字段非法都会抛出
 * 带路径的 {@link IllegalArgumentException}，由 {@code AnimationModule} 转为
 * 模块启用失败，避免带病上线。</p>
 */
public final class AnimationSettings {

    private final AnimationLimits limits;
    private final AnimationConflictPolicy conflictPolicy;
    private final List<ParticlePreset> presets;

    public AnimationSettings(
            AnimationLimits limits,
            AnimationConflictPolicy conflictPolicy,
            List<ParticlePreset> presets) {
        if (limits == null) {
            throw new IllegalArgumentException("limits must not be null");
        }
        if (conflictPolicy == null) {
            throw new IllegalArgumentException("conflictPolicy must not be null");
        }
        this.limits = limits;
        this.conflictPolicy = conflictPolicy;
        this.presets = List.copyOf(presets == null ? List.of() : presets);
    }

    /** 与 {@code modules/animation.yml} 一致的默认设置（不含自定义预设）。 */
    public static AnimationSettings defaults() {
        return new AnimationSettings(AnimationLimits.defaults(), AnimationConflictPolicy.REPLACE, List.of());
    }

    /**
     * 从配置读取并校验。
     *
     * @throws IllegalArgumentException 任一字段越界、未知参数或预设非法（消息含路径）
     */
    public static AnimationSettings from(ConfigFile config) {
        int maxTracks = intIn(config, "limits.max-tracks",
                AnimationLimits.DEFAULT_MAX_TRACKS, 1, 64);
        int maxKeyframes = intIn(config, "limits.max-keyframes",
                AnimationLimits.DEFAULT_MAX_KEYFRAMES_PER_TRACK, 1, 512);
        long maxDuration = longIn(config, "limits.max-duration-ticks",
                AnimationLimits.DEFAULT_MAX_DURATION_TICKS, 1L, 72000L);
        int maxActive = intIn(config, "limits.max-active",
                AnimationLimits.DEFAULT_MAX_ACTIVE_PLAYBACKS, 1, 2048);
        int maxParticles = intIn(config, "limits.max-particles",
                AnimationLimits.DEFAULT_MAX_PARTICLES_PER_PLAY, 1, 4096);
        AnimationLimits limits = new AnimationLimits(
                maxTracks, maxKeyframes, maxDuration, maxActive, maxParticles);

        AnimationConflictPolicy policy;
        try {
            policy = AnimationConflictPolicy.parse(config.getString("conflict-policy", "replace"));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("conflict-policy 配置无效：" + error.getMessage(), error);
        }

        List<ParticlePreset> presets = new ArrayList<>();
        Map<String, Object> section;
        try {
            section = config.getSection("presets");
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("presets 必须是映射", error);
        }
        Map<String, Object> ordered = new TreeMap<>(section);
        java.util.Set<String> seenIds = new java.util.HashSet<>();
        for (Map.Entry<String, Object> entry : ordered.entrySet()) {
            String rawId = entry.getKey();
            String path = "presets." + rawId;
            String id = canonicalPresetId(rawId);
            if (!ParticlePreset.isValidId(id)) {
                throw new IllegalArgumentException(path + " 预设 ID 非法：" + rawId);
            }
            if (!seenIds.add(id)) {
                throw new IllegalArgumentException(path + " 与另一配置键归一化为同一预设 ID：" + id);
            }
            if (!(entry.getValue() instanceof Map<?, ?> rawMap)) {
                throw new IllegalArgumentException(path + " 必须是映射（shape/particle/参数）");
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (Map.Entry<?, ?> item : rawMap.entrySet()) {
                values.put(String.valueOf(item.getKey()), item.getValue());
            }
            Object shapeRaw = values.remove("shape");
            if (shapeRaw == null) {
                throw new IllegalArgumentException(path + " 缺少 shape");
            }
            ParticleShape shape;
            try {
                shape = ParticleShape.parse(String.valueOf(shapeRaw));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(path + ".shape 配置无效：" + error.getMessage(), error);
            }
            if (!values.containsKey("particle")) {
                throw new IllegalArgumentException(path + " 缺少 particle");
            }
            try {
                presets.add(ParticlePresetDefaults.build(id, shape, values));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(path + " 配置无效：" + error.getMessage(), error);
            }
        }
        return new AnimationSettings(limits, policy, presets);
    }

    /** 配置预设键归一化：未带命名空间时补 {@code octant:}，统一小写。 */
    public static String canonicalPresetId(String key) {
        String value = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return value;
        }
        return value.indexOf(':') >= 0 ? value : "octant:" + value;
    }

    public AnimationLimits limits() {
        return limits;
    }

    public AnimationConflictPolicy conflictPolicy() {
        return conflictPolicy;
    }

    /** 配置中声明的自定义/覆盖预设（保持配置键字典序）。 */
    public List<ParticlePreset> presets() {
        return presets;
    }

    private static int intIn(ConfigFile config, String path, int fallback, int min, int max) {
        if (!config.has(path)) {
            return fallback;
        }
        int value;
        try {
            value = config.getInt(path, fallback);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException(path + " 必须是整数");
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(path + " 必须在 " + min + ".." + max + "，实际 " + value);
        }
        return value;
    }

    private static long longIn(ConfigFile config, String path, long fallback, long min, long max) {
        if (!config.has(path)) {
            return fallback;
        }
        long value;
        try {
            value = config.getLong(path, fallback);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException(path + " 必须是整数");
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(path + " 必须在 " + min + ".." + max + "，实际 " + value);
        }
        return value;
    }
}
