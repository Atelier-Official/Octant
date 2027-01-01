package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** SX-Item 适配；ID 使用 {@code sxitem:物品键}。 */
public final class SxItemSource implements ItemSourceProvider {

    private final Method getItemManager;
    private final Method isSxItem;
    private final Method getItemKey;
    private final Method getItem;

    public SxItemSource(Plugin owner) throws ReflectiveOperationException {
        Class<?> api = ReflectiveSupport.type(owner, "github.saukiya.sxitem.SXItem");
        Class<?> manager = ReflectiveSupport.type(owner, "github.saukiya.sxitem.data.item.ItemManager");
        this.getItemManager = ReflectiveSupport.method(api, "getItemManager");
        this.isSxItem = ReflectiveSupport.method(manager, "isSXItem", ItemStack.class);
        this.getItemKey = ReflectiveSupport.method(manager, "getItemKey", ItemStack.class);
        this.getItem = ReflectiveSupport.method(manager, "getItem", String.class, Object[].class);
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.SXITEM;
    }

    @Override
    public int priority() {
        return 130;
    }

    @Override
    public boolean supports(String namespace) {
        return "sxitem".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        Object manager = manager();
        if (item == null || manager == null) {
            return Optional.empty();
        }
        try {
            Object custom = ReflectiveSupport.invoke(isSxItem, manager, item);
            if (!Boolean.TRUE.equals(custom)) {
                return Optional.empty();
            }
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(getItemKey, manager, item));
            return id.isBlank() ? Optional.empty()
                    : Optional.of(new ItemRef("sxitem", id, item.getAmount()));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        Object manager = manager();
        if (manager == null) {
            return Optional.empty();
        }
        try {
            Object item = ReflectiveSupport.invoke(getItem, manager, ref.id(), new Object[0]);
            return ReflectiveSupport.stack(item);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private Object manager() {
        try {
            return ReflectiveSupport.invoke(getItemManager, null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
