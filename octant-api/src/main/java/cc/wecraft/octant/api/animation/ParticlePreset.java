package cc.wecraft.octant.api.animation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 命名粒子预设：形状 + 参数 schema（含默认值）。
 *
 * <p>ID 采用 {@code <namespace>:<path>}，路径允许小写字母、数字、短横线与
 * 下划线（例如 {@code octant:flame-ring}）；未带命名空间的查询按
 * {@code octant:} 归一化，因此旧写法 {@code flame-ring} 仍可解析。</p>
 *
 * @param id         预设 ID
 * @param shape      几何形状
 * @param parameters 参数 schema，名字唯一且至少包含 {@code particle}/{@code count}/{@code speed}
 */
public record ParticlePreset(String id, ParticleShape shape, List<ParticleParameter> parameters) {

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern PATH = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    public ParticlePreset {
        id = Objects.requireNonNull(id, "id").trim();
        if (!isValidId(id)) {
            throw new IllegalArgumentException("invalid particle preset id: " + id
                    + " (expected <namespace>:<path>)");
        }
        shape = Objects.requireNonNull(shape, "shape");
        parameters = List.copyOf(Objects.requireNonNull(parameters, "parameters"));
        if (parameters.isEmpty()) {
            throw new IllegalArgumentException("particle preset " + id + " must declare parameters");
        }
        Map<String, ParticleParameter> byName = new LinkedHashMap<>();
        for (ParticleParameter parameter : parameters) {
            Objects.requireNonNull(parameter, "parameter");
            if (byName.put(parameter.name(), parameter) != null) {
                throw new IllegalArgumentException("duplicate parameter " + parameter.name()
                        + " in particle preset " + id);
            }
        }
        for (String required : List.of("particle", "count", "speed")) {
            if (!byName.containsKey(required)) {
                throw new IllegalArgumentException("particle preset " + id
                        + " is missing required parameter " + required);
            }
        }
    }

    /** 按名字查找参数 schema。 */
    public Optional<ParticleParameter> parameter(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (ParticleParameter parameter : parameters) {
            if (parameter.name().equals(name)) {
                return Optional.of(parameter);
            }
        }
        return Optional.empty();
    }

    /** 参数名到默认值字符串的只读映射（保持声明顺序）。 */
    public Map<String, String> defaults() {
        Map<String, String> defaults = new LinkedHashMap<>();
        for (ParticleParameter parameter : parameters) {
            defaults.put(parameter.name(), parameter.defaultValue());
        }
        return Collections.unmodifiableMap(defaults);
    }

    /** 是否为合法的 {@code <namespace>:<path>} 预设 ID。 */
    public static boolean isValidId(String id) {
        if (id == null) {
            return false;
        }
        String value = id.trim();
        int separator = value.indexOf(':');
        if (separator <= 0 || separator != value.lastIndexOf(':') || separator == value.length() - 1) {
            return false;
        }
        return NAMESPACE.matcher(value.substring(0, separator)).matches()
                && PATH.matcher(value.substring(separator + 1)).matches();
    }
}
