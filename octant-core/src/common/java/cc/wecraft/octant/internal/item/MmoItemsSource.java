package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;

/**
 * MMOItems 适配。
 *
 * <p>MMOItems 的物品键是“类型 + ID”两段，Octant 用
 * {@code mmoitems:类型:物品ID} 表达，例如 {@code mmoitems:SWORD:RUBY}。
 * 反射只在本类构造时解析 API，后续每次调用只做方法 invoke。</p>
 */
public final class MmoItemsSource implements ItemSourceProvider {

    private final Plugin owner;
    private final Field pluginField;
    private final Method getItems;
    private final Method getItem;
    private final Method typeGet;
    private final Method getTypeName;
    private final Method getID;

    public MmoItemsSource(Plugin owner) throws ReflectiveOperationException {
        this.owner = owner;
        Class<?> mmoItems = ReflectiveSupport.type(owner, "net.Indyuce.mmoitems.MMOItems");
        Class<?> manager = ReflectiveSupport.type(owner, "net.Indyuce.mmoitems.manager.ItemManager");
        Class<?> type = ReflectiveSupport.type(owner, "net.Indyuce.mmoitems.api.Type");
        this.pluginField = mmoItems.getField("plugin");
        this.getItems = ReflectiveSupport.method(mmoItems, "getItems");
        this.getItem = ReflectiveSupport.method(manager, "getItem", type, String.class);
        this.typeGet = ReflectiveSupport.method(type, "get", String.class);
        this.getTypeName = ReflectiveSupport.method(mmoItems, "getTypeName", ItemStack.class);
        this.getID = ReflectiveSupport.method(mmoItems, "getID", ItemStack.class);
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.MMOITEMS;
    }

    @Override
    public int priority() {
        return 200;
    }

    @Override
    public boolean supports(String namespace) {
        return "mmoitems".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || !ready()) {
            return Optional.empty();
        }
        try {
            String type = ReflectiveSupport.text(ReflectiveSupport.invoke(getTypeName, null, item));
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(getID, null, item));
            if (type.isBlank() || id.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new ItemRef("mmoitems", type + ":" + id, item.getAmount()));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        if (!ready()) {
            return Optional.empty();
        }
        int separator = ref.id().indexOf(':');
        if (separator <= 0 || separator == ref.id().length() - 1) {
            return Optional.empty();
        }
        String typeName = ref.id().substring(0, separator);
        String itemId = ref.id().substring(separator + 1);
        try {
            Object type = ReflectiveSupport.invoke(typeGet, null, typeName);
            if (type == null) {
                return Optional.empty();
            }
            Object manager = ReflectiveSupport.invoke(getItems, pluginInstance());
            if (manager == null) {
                return Optional.empty();
            }
            Object item = ReflectiveSupport.invoke(getItem, manager, type, itemId);
            return ReflectiveSupport.stack(item);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private boolean ready() {
        return pluginInstance() != null;
    }

    private Object pluginInstance() {
        try {
            return pluginField.get(null);
        } catch (IllegalAccessException ignored) {
            return null;
        }
    }
}
