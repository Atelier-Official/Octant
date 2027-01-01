package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** RPGItems 适配；ID 使用 {@code rpgitems:物品名}。 */
public final class RpgItemsSource implements ItemSourceProvider {

    private final Plugin owner;
    private final Method toRPGItem;
    private final Method getItem;
    private final Method getName;
    private final Method toItemStack;

    public RpgItemsSource(Plugin owner) throws ReflectiveOperationException {
        this.owner = owner;
        Class<?> manager = ReflectiveSupport.type(owner, "think.rpgitems.item.ItemManager");
        Class<?> item = ReflectiveSupport.type(owner, "think.rpgitems.item.RPGItem");
        this.toRPGItem = ReflectiveSupport.method(manager, "toRPGItem", ItemStack.class);
        this.getItem = ReflectiveSupport.method(manager, "getItem", String.class);
        this.getName = ReflectiveSupport.method(item, "getName");
        this.toItemStack = ReflectiveSupport.method(item, "toItemStack");
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.RPGITEMS;
    }

    @Override
    public int priority() {
        return 140;
    }

    @Override
    public boolean supports(String namespace) {
        return "rpgitems".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || !ready()) {
            return Optional.empty();
        }
        try {
            Object result = ReflectiveSupport.invoke(toRPGItem, null, item);
            if (!(result instanceof Optional<?> optional) || optional.isEmpty()) {
                return Optional.empty();
            }
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(getName, optional.get()));
            return id.isBlank() ? Optional.empty()
                    : Optional.of(new ItemRef("rpgitems", id, item.getAmount()));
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
            Object result = ReflectiveSupport.invoke(getItem, null, ref.id());
            if (!(result instanceof Optional<?> optional) || optional.isEmpty()) {
                return Optional.empty();
            }
            return ReflectiveSupport.stack(
                    ReflectiveSupport.invoke(toItemStack, optional.get()));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private boolean ready() {
        return owner.isEnabled();
    }
}
