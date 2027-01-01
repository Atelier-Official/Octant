package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Locale;
import java.util.Optional;

/** 原版材质来源；排在所有自定义来源之后，避免把自定义物品误判成原版。 */
public final class VanillaItemSource implements ItemSourceProvider {

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.VANILLA;
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public boolean supports(String namespace) {
        return "minecraft".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        // 带 PDC 的物品通常来自某个自定义物品插件；即使 provider 未装配，
        // 也不要把它的基础材质当成原版物品返回。
        if (meta != null && !meta.getPersistentDataContainer().isEmpty()) {
            return Optional.empty();
        }
        String id = item.getType().getKey().getKey().toLowerCase(Locale.ROOT);
        return Optional.of(new ItemRef("minecraft", id, item.getAmount()));
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        Material material = Material.matchMaterial(ref.id());
        if (material == null || material == Material.AIR) {
            return Optional.empty();
        }
        return Optional.of(new ItemStack(material, ref.amount()));
    }
}
