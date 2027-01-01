package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.ParticleParameter;
import cc.wecraft.octant.api.animation.ParticleParameterKind;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ParticleShape;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 粒子预设库 v1 默认实现：内置预设 + 配置自定义/覆盖预设，严格按 schema 解析。
 */
public final class SimpleParticlePresetService implements ParticlePresetService {

    private static final Pattern PARTICLE_KEY = Pattern.compile("[a-z0-9_]+");

    private final Map<String, ParticlePreset> presets;
    private final int maxParticlesPerPlay;

    public SimpleParticlePresetService(AnimationLimits limits) {
        this(limits, List.of());
    }

    public SimpleParticlePresetService(AnimationLimits limits, Collection<ParticlePreset> customPresets) {
        Objects.requireNonNull(limits, "limits");
        this.maxParticlesPerPlay = limits.maxParticlesPerPlay();
        Map<String, ParticlePreset> merged = new LinkedHashMap<>();
        for (ParticlePreset preset : ParticlePresetDefaults.builtins()) {
            merged.put(preset.id(), preset);
        }
        if (customPresets != null) {
            for (ParticlePreset preset : customPresets) {
                Objects.requireNonNull(preset, "custom preset");
                merged.put(preset.id(), preset);
            }
        }
        this.presets = Collections.unmodifiableMap(merged);
    }

    @Override
    public Set<String> ids() {
        return Collections.unmodifiableSet(new TreeSet<>(presets.keySet()));
    }

    @Override
    public Optional<ParticlePreset> find(String id) {
        String key = normalizeId(id);
        return key.isEmpty() ? Optional.empty() : Optional.ofNullable(presets.get(key));
    }

    @Override
    public ResolvedParticlePreset resolve(String id, Map<String, ?> overrides) {
        ParticlePreset preset = find(id).orElseThrow(() -> new AnimationException(
                "PRESET_UNKNOWN", "未知粒子预设：" + (id == null ? "" : id.trim())));
        String particle = "flame";
        Map<String, Double> numbers = new LinkedHashMap<>();
        for (ParticleParameter parameter : preset.parameters()) {
            if (parameter.kind() == ParticleParameterKind.PARTICLE) {
                particle = parameter.defaultValue();
            } else {
                numbers.put(parameter.name(), Double.parseDouble(parameter.defaultValue()));
            }
        }
        Map<String, ?> provided = overrides == null ? Map.of() : overrides;
        for (Map.Entry<String, ?> entry : provided.entrySet()) {
            String rawName = entry.getKey();
            if (rawName == null || rawName.isBlank()) {
                throw new AnimationException("PRESET_PARAMETER_INVALID",
                        "预设 " + preset.id() + " 参数名不能为空");
            }
            String name = rawName.trim().toLowerCase(Locale.ROOT);
            ParticleParameter parameter = preset.parameter(name).orElseThrow(() -> new AnimationException(
                    "PRESET_PARAMETER_UNKNOWN",
                    "预设 " + preset.id() + " 不支持参数 " + name));
            Object rawValue = entry.getValue();
            if (parameter.kind() == ParticleParameterKind.PARTICLE) {
                particle = parseParticle(preset, name, rawValue);
                continue;
            }
            double value;
            try {
                value = ParticlePresetDefaults.parseNumber(name, rawValue);
            } catch (IllegalArgumentException error) {
                throw new AnimationException("PRESET_PARAMETER_INVALID",
                        "预设 " + preset.id() + " 参数 " + name + " 非法：" + error.getMessage());
            }
            if (value < parameter.min() || value > parameter.max()) {
                throw new AnimationException("PRESET_PARAMETER_INVALID",
                        "预设 " + preset.id() + " 参数 " + name + " 必须在 "
                                + parameter.min() + ".." + parameter.max() + "，实际 " + value);
            }
            if (parameter.kind() == ParticleParameterKind.INTEGER && value != Math.rint(value)) {
                throw new AnimationException("PRESET_PARAMETER_INVALID",
                        "预设 " + preset.id() + " 参数 " + name + " 必须是整数，实际 " + value);
            }
            numbers.put(name, value);
        }
        double count = numbers.getOrDefault("count", 0.0D);
        if (count > maxParticlesPerPlay) {
            throw new AnimationException("PRESET_LIMIT",
                    "预设 " + preset.id() + " 粒子数 " + (int) count
                            + " 超过模块上限 " + maxParticlesPerPlay);
        }
        return new ResolvedParticlePreset(preset.id(), preset.shape(), particle, numbers);
    }

    private static String parseParticle(ParticlePreset preset, String name, Object rawValue) {
        if (!(rawValue instanceof CharSequence text)) {
            throw new AnimationException("PRESET_PARAMETER_INVALID",
                    "预设 " + preset.id() + " 参数 " + name + " 必须是粒子键名字符串");
        }
        String value = text.toString().trim().toLowerCase(Locale.ROOT);
        if (!PARTICLE_KEY.matcher(value).matches()) {
            throw new AnimationException("PRESET_PARAMETER_INVALID",
                    "预设 " + preset.id() + " 粒子键名非法：" + rawValue);
        }
        return value;
    }

    private static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return "";
        }
        if (value.indexOf(':') < 0) {
            value = "octant:" + value;
        }
        return ParticlePreset.isValidId(value) ? value : "";
    }
}
