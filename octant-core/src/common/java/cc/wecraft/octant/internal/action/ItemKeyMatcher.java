package cc.wecraft.octant.internal.action;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Locale;
import java.util.Set;

/**
 * 触发器物品键匹配。
 *
 * <p>支持三类来源：原版材质键、自定义物品插件写入的 PDC 标记键、以及
 * 常见 {@code item_id}/{@code item} 字符串值。自定义键只在配置里带命名空间
 * 时扫描 PDC，原版匹配不会为每个物品付额外成本。</p>
 */
public final class ItemKeyMatcher {

    private static final Set<String> COMMON_ID_KEYS = Set.of(
            "item_id", "item", "id", "custom_item", "custom_item_id");

    private ItemKeyMatcher() {
    }

    public static boolean matches(ItemStack item, String configured) {
        if (item == null || item.getType() == Material.AIR || configured == null
                || configured.isBlank()) {
            return false;
        }
        String normalized = normalize(configured);
        if (normalized.equals(item.getType().getKey().toString().toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (!configured.contains(":") || "minecraft".equals(namespace(normalized))) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer container = meta.getPersistentDataContainer();
        String namespace = namespace(normalized);
        String id = id(normalized);
        for (NamespacedKey key : container.getKeys()) {
            String keyText = key.toString().toLowerCase(Locale.ROOT);
            if (keyText.equals(normalized)) {
                return true;
            }
            String value = container.get(key, PersistentDataType.STRING);
            if (value == null) {
                continue;
            }
            String normalizedValue = value.trim().toLowerCase(Locale.ROOT);
            boolean valueMatches = normalizedValue.equals(normalized)
                    || normalizedValue.equals(namespace + ":" + id)
                    || (normalizedValue.equals(id)
                    && (key.getNamespace().equalsIgnoreCase(namespace)
                    || COMMON_ID_KEYS.contains(key.getKey().toLowerCase(Locale.ROOT))));
            if (valueMatches) {
                return true;
            }
        }
        return false;
    }

    /** 方块键、材质键这类已经是字符串的场景。 */
    public static boolean matchesKey(String actual, String configured) {
        if (actual == null || actual.isBlank() || configured == null || configured.isBlank()) {
            return false;
        }
        return normalize(configured).equals(actual.trim().toLowerCase(Locale.ROOT));
    }

    private static String normalize(String configured) {
        String value = configured.trim().toLowerCase(Locale.ROOT);
        return value.contains(":") ? value : "minecraft:" + value;
    }

    private static String namespace(String normalized) {
        int colon = normalized.indexOf(':');
        return colon < 0 ? "" : normalized.substring(0, colon);
    }

    private static String id(String normalized) {
        int colon = normalized.indexOf(':');
        return colon < 0 ? normalized : normalized.substring(colon + 1);
    }
}
