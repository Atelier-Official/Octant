package cc.wecraft.octant.api.item;

import java.util.Locale;
import java.util.Objects;

/**
 * 跨物品来源的稳定引用。
 *
 * <p>{@code namespace} 表示来源命名空间，例如 {@code minecraft}、{@code mmoitems}、
 * {@code nexo}；{@code id} 是该来源内部的稳定键；{@code amount} 至少为 1。</p>
 *
 * <p>本类型只描述引用，不携带 Bukkit {@code ItemStack}，因此可以安全地出现在配置、
 * 菜单和跨模块 API 中。需要实际物品堆时，由 {@code ItemService} 在核心内解析。</p>
 */
public record ItemRef(String namespace, String id, int amount) {

    public ItemRef {
        namespace = normalizeNamespace(namespace);
        id = normalizeId(id);
        amount = Math.max(1, amount);
    }

    /**
     * 解析 {@code namespace:id} 或裸 id；裸 id 默认 {@code minecraft}。
     *
     * <p>{@code id} 允许再包含冒号，用于 MMOItems 的 {@code 类型:物品ID}、
     * ItemsAdder/CraftEngine 的 {@code 命名空间:物品ID} 这类二段键。
     * 只按第一个冒号切来源命名空间。</p>
     */
    public static ItemRef parse(String key) {
        return parse(key, 1);
    }

    /**
     * 解析 {@code namespace:id} 或裸 id，并指定数量。
     */
    public static ItemRef parse(String key, int amount) {
        String value = requireText(key, "item key");
        int separator = value.indexOf(':');
        if (separator < 0) {
            return new ItemRef("minecraft", value, amount);
        }
        String namespace = value.substring(0, separator);
        String id = value.substring(separator + 1);
        if (namespace.isBlank() || id.isBlank()) {
            throw new IllegalArgumentException("invalid item key: " + value);
        }
        return new ItemRef(namespace, id, amount);
    }

    public static ItemRef of(String namespace, String id) {
        return new ItemRef(namespace, id, 1);
    }

    public static ItemRef of(String namespace, String id, int amount) {
        return new ItemRef(namespace, id, amount);
    }

    public String key() {
        return namespace + ":" + id;
    }

    public ItemRef withAmount(int newAmount) {
        return new ItemRef(namespace, id, newAmount);
    }

    /** 忽略数量，只比较来源与物品键。 */
    public boolean sameItem(ItemRef other) {
        return other != null && namespace.equals(other.namespace) && id.equals(other.id);
    }

    private static String normalizeNamespace(String value) {
        return requireText(value, "namespace").toLowerCase(Locale.ROOT);
    }

    private static String normalizeId(String value) {
        return requireText(value, "id");
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
