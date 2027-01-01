package cc.wecraft.octant.api.stat;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 属性键。
 *
 * <p>属性键由命名空间与本地 ID 组成，例如 {@code octant:attack-power}。
 * 命名空间用于把不同插件、不同业务线的属性隔开，避免两个插件都定义
 * {@code attack-power} 时互相覆盖。解析裸键时默认命名空间为 {@code octant}。</p>
 *
 * <p>本类型只描述键，不携带基础值、上下限或任何 Bukkit 类型；这些元数据由
 * {@link StatDefinition} 与 {@link StatService} 管理。</p>
 */
public record StatKey(String namespace, String id) {

    /** 裸键默认归到 Octant 命名空间。 */
    public static final String DEFAULT_NAMESPACE = "octant";

    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]{1,128}");

    public StatKey {
        namespace = normalize(namespace, "namespace", NAMESPACE_PATTERN);
        id = normalize(id, "id", ID_PATTERN);
    }

    /**
     * 解析 {@code namespace:id} 或裸 id；裸 id 默认 {@code octant}。
     *
     * <p>只按第一个冒号切命名空间，ID 中可以继续包含冒号以外的合法字符；
     * 不允许空命名空间、空 ID 或路径式字符。</p>
     */
    public static StatKey parse(String value) {
        String text = requireText(value, "stat key");
        int separator = text.indexOf(':');
        if (separator < 0) {
            return new StatKey(DEFAULT_NAMESPACE, text);
        }
        String namespace = text.substring(0, separator);
        String id = text.substring(separator + 1);
        if (namespace.isBlank() || id.isBlank()) {
            throw new IllegalArgumentException("invalid stat key: " + text);
        }
        return new StatKey(namespace, id);
    }

    public static StatKey of(String namespace, String id) {
        return new StatKey(namespace, id);
    }

    /** 稳定的完整键，用于持久化、日志与比较。 */
    public String key() {
        return namespace + ":" + id;
    }

    private static String normalize(String value, String field, Pattern pattern) {
        String text = requireText(value, field).toLowerCase(Locale.ROOT);
        if (!pattern.matcher(text).matches()) {
            throw new IllegalArgumentException("invalid stat " + field + ": " + value);
        }
        return text;
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
