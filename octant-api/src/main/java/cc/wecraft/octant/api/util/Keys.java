package cc.wecraft.octant.api.util;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * {@link NamespacedKey} 的缓存工厂。
 *
 * <p>{@code NamespacedKey} 每次构造都会校验命名空间与键名，并把两段都转成小写。
 * 在技能命中、每 tick 触发这类热路径上反复 {@code new NamespacedKey(plugin, "x")}
 * 是白白的开销，而键本身在插件生命周期内是常量。本类按 {@code namespace:path}
 * 做一次缓存，之后直接返回同一个实例。</p>
 *
 * <p>缓存不设上限，也不做淘汰：键名来自代码里的常量，数量是固定的。若确实要
 * 动态生成键（例如带玩家 UUID 的键），请自己构造，不要走这里。</p>
 */
public final class Keys {

    private static final ConcurrentMap<String, NamespacedKey> CACHE = new ConcurrentHashMap<>();

    private Keys() {
    }

    /**
     * 以插件名作为命名空间取键；插件名会转成小写。
     */
    public static NamespacedKey of(Plugin plugin, String name) {
        Objects.requireNonNull(plugin, "plugin");
        return of(plugin.getName().toLowerCase(Locale.ROOT), name);
    }

    /**
     * 以显式命名空间取键；命名空间与键名都会转成小写并校验合法性。
     *
     * <p>命名空间或键名为 null、空白、含非法字符时抛 {@code IllegalArgumentException}，
     * 与 {@link NamespacedKey} 的构造口径一致。</p>
     */
    public static NamespacedKey of(String namespace, String name) {
        String cleanNamespace = normalize(namespace, "namespace");
        String cleanName = normalize(name, "name");
        String id = cleanNamespace + ':' + cleanName;
        return CACHE.computeIfAbsent(id, ignored -> new NamespacedKey(cleanNamespace, cleanName));
    }

    /**
     * {@code minecraft:} 命名空间下的键。
     */
    public static NamespacedKey minecraft(String name) {
        return of(NamespacedKey.MINECRAFT, name);
    }

    /**
     * 解析 {@code namespace:path} 文本；无法解析或键名非法时返回空，不抛异常。
     */
    public static Optional<NamespacedKey> parse(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            NamespacedKey parsed = NamespacedKey.fromString(text.trim().toLowerCase(Locale.ROOT));
            return Optional.ofNullable(parsed);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    /**
     * 当前缓存的键数量，用于诊断。
     */
    public static int cached() {
        return CACHE.size();
    }

    private static String normalize(String value, String label) {
        Objects.requireNonNull(value, label);
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }
}
