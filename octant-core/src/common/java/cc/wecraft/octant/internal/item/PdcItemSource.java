package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 通用 PDC 识别来源。
 *
 * <p>它只负责识别，不负责创建：未知插件把物品 ID 写进常见 PDC 键时，
 * {@code identify()} 仍能给出可比较的 {@code custom:id}。这样触发器、
 * 菜单和业务键不会因为暂时没有专用 provider 就完全失效。</p>
 */
public final class PdcItemSource implements ItemSourceProvider {

    private static final Set<String> COMMON_KEYS = Set.of(
            "item_id", "item", "id", "custom_item", "custom_item_id");

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.CUSTOM;
    }

    @Override
    public int priority() {
        return 1;
    }

    @Override
    public boolean supports(String namespace) {
        return "custom".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        PersistentDataContainer container = meta.getPersistentDataContainer();
        for (NamespacedKey key : container.getKeys()) {
            if (!COMMON_KEYS.contains(key.getKey().toLowerCase(Locale.ROOT))) {
                continue;
            }
            String value = container.get(key, PersistentDataType.STRING);
            if (value == null || value.isBlank()) {
                continue;
            }
            return Optional.of(new ItemRef("custom", value.trim(), item.getAmount()));
        }
        return Optional.empty();
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        return Optional.empty();
    }
}
