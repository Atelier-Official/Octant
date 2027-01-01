package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.ParticleParameter;
import cc.wecraft.octant.api.animation.ParticleParameterKind;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticleShape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 粒子预设库 v1 的内置预设与 schema 构造器。
 *
 * <p>形状决定可用参数集合：{@code particle/count/radius/speed} 为通用参数，
 * {@code y-offset} 用于 ring/helix/sphere，{@code height}/{@code turns} 仅用于
 * helix。所有数值范围在 schema 中固定；自定义预设同样必须通过此构造器，
 * 保证内置与配置来源共用同一套校验口径。</p>
 */
public final class ParticlePresetDefaults {

    public static final double COUNT_MIN = 1.0D;
    public static final double COUNT_MAX = 512.0D;
    public static final double RADIUS_MIN = 0.0D;
    public static final double RADIUS_MAX = 16.0D;
    public static final double HEIGHT_MIN = 0.0D;
    public static final double HEIGHT_MAX = 16.0D;
    public static final double TURNS_MIN = 0.25D;
    public static final double TURNS_MAX = 8.0D;
    public static final double OFFSET_MIN = -8.0D;
    public static final double OFFSET_MAX = 8.0D;
    public static final double SPEED_MIN = 0.0D;
    public static final double SPEED_MAX = 1.0D;

    private static final Pattern PARTICLE_KEY = Pattern.compile("[a-z0-9_]+");
    private static final Set<String> ALL_PARAMETERS =
            Set.of("particle", "count", "radius", "height", "turns", "y-offset", "speed");

    private ParticlePresetDefaults() {
    }

    /** 随模块内置的 5 个预设（另有 frost-ring 由 modules/animation.yml 提供）。 */
    public static List<ParticlePreset> builtins() {
        List<ParticlePreset> presets = new ArrayList<>();
        presets.add(build("octant:flame-ring", ParticleShape.RING, map(
                "particle", "flame", "count", 24, "radius", 1.5D, "y-offset", 0.0D, "speed", 0.01D)));
        presets.add(build("octant:ember-spiral", ParticleShape.HELIX, map(
                "particle", "flame", "count", 36, "radius", 1.2D, "height", 2.4D,
                "turns", 2.0D, "y-offset", 0.0D, "speed", 0.01D)));
        presets.add(build("octant:flame-burst", ParticleShape.POINT, map(
                "particle", "flame", "count", 32, "radius", 1.2D, "speed", 0.05D)));
        presets.add(build("octant:arcane-sphere", ParticleShape.SPHERE, map(
                "particle", "end_rod", "count", 36, "radius", 1.6D, "y-offset", 0.0D, "speed", 0.0D)));
        presets.add(build("octant:soul-helix", ParticleShape.HELIX, map(
                "particle", "soul_fire_flame", "count", 32, "radius", 0.8D, "height", 2.0D,
                "turns", 1.5D, "y-offset", 0.0D, "speed", 0.0D)));
        return List.copyOf(presets);
    }

    /**
     * 按形状 schema 与覆盖值构造预设。
     *
     * @throws IllegalArgumentException 未知参数、非法值或缺少必需项
     */
    public static ParticlePreset build(String id, ParticleShape shape, Map<String, ?> overrides) {
        if (shape == null) {
            throw new IllegalArgumentException("particle shape must not be null");
        }
        Map<String, Object> values = defaultsFor(shape);
        Map<String, ?> supplied = overrides == null ? Map.of() : overrides;
        for (Map.Entry<String, ?> entry : supplied.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("preset parameter name must not be blank");
            }
            String normalizedKey = key.trim();
            if (!ALL_PARAMETERS.contains(normalizedKey) || !allowedFor(shape).contains(normalizedKey)) {
                throw new IllegalArgumentException("unknown parameter '" + normalizedKey
                        + "' for shape " + shape.key());
            }
            if ("particle".equals(normalizedKey)) {
                values.put(normalizedKey, normalizeParticle(entry.getValue()));
            } else {
                double number = parseNumber(normalizedKey, entry.getValue());
                Range range = range(normalizedKey);
                if (number < range.min() || number > range.max()) {
                    throw new IllegalArgumentException("parameter " + normalizedKey
                            + " must be in " + format(range.min()) + ".." + format(range.max())
                            + ", got " + format(number));
                }
                if ("count".equals(normalizedKey)) {
                    if (number != Math.rint(number)) {
                        throw new IllegalArgumentException("parameter count must be an integer, got "
                                + format(number));
                    }
                    values.put(normalizedKey, (int) Math.round(number));
                } else {
                    values.put(normalizedKey, number);
                }
            }
        }
        return new ParticlePreset(id, shape, parameters(shape, values));
    }

    /** 将数字参数解析为 double，仅接受有限 Number 或可解析的字符串。 */
    public static double parseNumber(String name, Object raw) {
        double value;
        if (raw instanceof Number number) {
            value = number.doubleValue();
        } else if (raw instanceof CharSequence text) {
            String trimmed = text.toString().trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("parameter " + name + " must be a number");
            }
            try {
                value = Double.parseDouble(trimmed);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("parameter " + name + " must be a number, got: " + raw);
            }
        } else {
            throw new IllegalArgumentException("parameter " + name + " must be a number, got: " + raw);
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("parameter " + name + " must be finite, got: " + raw);
        }
        return value;
    }

    private static String normalizeParticle(Object raw) {
        if (!(raw instanceof CharSequence text)) {
            throw new IllegalArgumentException("parameter particle must be a string, got: " + raw);
        }
        String key = text.toString().trim().toLowerCase(Locale.ROOT);
        if (!PARTICLE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("invalid particle key: " + raw);
        }
        return key;
    }

    private static Map<String, Object> defaultsFor(ParticleShape shape) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("particle", "flame");
        values.put("count", 12);
        values.put("radius", 1.0D);
        if (shape == ParticleShape.HELIX) {
            values.put("height", 2.0D);
            values.put("turns", 1.5D);
        }
        if (shape != ParticleShape.POINT) {
            values.put("y-offset", 0.0D);
        }
        values.put("speed", 0.02D);
        return values;
    }

    private static Set<String> allowedFor(ParticleShape shape) {
        return switch (shape) {
            case POINT -> Set.of("particle", "count", "radius", "speed");
            case RING, SPHERE -> Set.of("particle", "count", "radius", "y-offset", "speed");
            case HELIX -> Set.of("particle", "count", "radius", "height", "turns", "y-offset", "speed");
        };
    }

    private static List<ParticleParameter> parameters(ParticleShape shape, Map<String, Object> values) {
        List<ParticleParameter> parameters = new ArrayList<>();
        parameters.add(new ParticleParameter("particle", ParticleParameterKind.PARTICLE,
                String.valueOf(values.get("particle")), 0.0D, 0.0D));
        parameters.add(integerParameter("count", values));
        parameters.add(numberParameter("radius", values));
        if (shape == ParticleShape.HELIX) {
            parameters.add(numberParameter("height", values));
            parameters.add(numberParameter("turns", values));
        }
        if (shape != ParticleShape.POINT) {
            parameters.add(numberParameter("y-offset", values));
        }
        parameters.add(numberParameter("speed", values));
        return List.copyOf(parameters);
    }

    private static ParticleParameter integerParameter(String name, Map<String, Object> values) {
        Range range = range(name);
        int value = ((Number) values.get(name)).intValue();
        return new ParticleParameter(name, ParticleParameterKind.INTEGER,
                Integer.toString(value), range.min(), range.max());
    }

    private static ParticleParameter numberParameter(String name, Map<String, Object> values) {
        Range range = range(name);
        double value = ((Number) values.get(name)).doubleValue();
        return new ParticleParameter(name, ParticleParameterKind.NUMBER,
                format(value), range.min(), range.max());
    }

    private static Range range(String name) {
        return switch (name) {
            case "count" -> new Range(COUNT_MIN, COUNT_MAX);
            case "radius" -> new Range(RADIUS_MIN, RADIUS_MAX);
            case "height" -> new Range(HEIGHT_MIN, HEIGHT_MAX);
            case "turns" -> new Range(TURNS_MIN, TURNS_MAX);
            case "y-offset" -> new Range(OFFSET_MIN, OFFSET_MAX);
            case "speed" -> new Range(SPEED_MIN, SPEED_MAX);
            default -> throw new IllegalArgumentException("unknown numeric parameter " + name);
        };
    }

    private static String format(double value) {
        return Double.toString(value);
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            result.put((String) pairs[index], pairs[index + 1]);
        }
        return result;
    }

    private record Range(double min, double max) {
    }
}
