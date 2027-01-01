package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;

/** NeigeItems 适配；ID 使用 {@code neigeitems:物品ID}。 */
public final class NeigeItemsSource implements ItemSourceProvider {

    private final Field instanceField;
    private final Method getItemStack;
    private final Method getItemId;

    public NeigeItemsSource(Plugin owner) throws ReflectiveOperationException {
        Class<?> manager = ReflectiveSupport.type(owner, "pers.neige.neigeitems.manager.ItemManager");
        this.instanceField = manager.getField("INSTANCE");
        this.getItemStack = ReflectiveSupport.method(manager, "getItemStack", String.class);
        this.getItemId = ReflectiveSupport.method(manager, "getItemId", ItemStack.class);
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.NEIGEITEMS;
    }

    @Override
    public int priority() {
        return 190;
    }

    @Override
    public boolean supports(String namespace) {
        return "neigeitems".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || instance() == null) {
            return Optional.empty();
        }
        try {
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(getItemId, instance(), item));
            return id.isBlank()
                    ? Optional.empty()
                    : Optional.of(new ItemRef("neigeitems", id, item.getAmount()));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        Object manager = instance();
        if (manager == null) {
            return Optional.empty();
        }
        try {
            Object item = ReflectiveSupport.invoke(getItemStack, manager, ref.id());
            return ReflectiveSupport.stack(item);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private Object instance() {
        try {
            return instanceField.get(null);
        } catch (IllegalAccessException ignored) {
            return null;
        }
    }
}
