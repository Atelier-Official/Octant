package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** Oraxen 适配；ID 使用 {@code oraxen:物品ID}。 */
public final class OraxenSource implements ItemSourceProvider {

    private final Plugin owner;
    private final Method getIdByItem;
    private final Method getItemById;
    private final Method build;
    private final Object itemIdKey;

    public OraxenSource(Plugin owner) throws ReflectiveOperationException {
        this.owner = owner;
        Class<?> api = ReflectiveSupport.type(owner, "io.th0rgal.oraxen.api.OraxenItems");
        Class<?> builder = ReflectiveSupport.type(owner, "io.th0rgal.oraxen.items.ItemBuilder");
        this.getIdByItem = ReflectiveSupport.method(api, "getIdByItem", ItemStack.class);
        this.getItemById = ReflectiveSupport.method(api, "getItemById", String.class);
        this.build = ReflectiveSupport.method(builder, "build");
        this.itemIdKey = ReflectiveSupport.staticField(api, "ITEM_ID");
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.ORAXEN;
    }

    @Override
    public int priority() {
        return 170;
    }

    @Override
    public boolean supports(String namespace) {
        return "oraxen".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || !ready()) {
            return Optional.empty();
        }
        try {
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(getIdByItem, null, item));
            if (id.isBlank()) {
                id = readTag(item);
            }
            return id.isBlank() ? Optional.empty() : Optional.of(new ItemRef("oraxen", id, item.getAmount()));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        if (!ready()) {
            return Optional.empty();
        }
        try {
            Object builder = ReflectiveSupport.invoke(getItemById, null, ref.id());
            if (builder == null) {
                return Optional.empty();
            }
            Object raw = ReflectiveSupport.invoke(build, builder);
            if (!(raw instanceof ItemStack stack)) {
                return Optional.empty();
            }
            // Oraxen 的 build() 在部分版本不会主动写回 oraxen:id；
            // provider 补一次标签，保证 create -> identify 闭环。
            writeTag(stack, ref.id());
            return Optional.of(stack);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private String readTag(ItemStack stack) {
        if (!(itemIdKey instanceof NamespacedKey key)) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return "";
        }
        String value = meta.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return value == null ? "" : value.trim();
    }

    private void writeTag(ItemStack stack, String id) {
        if (!(itemIdKey instanceof NamespacedKey key)) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, id);
        stack.setItemMeta(meta);
    }

    private boolean ready() {
        return owner.isEnabled();
    }
}
