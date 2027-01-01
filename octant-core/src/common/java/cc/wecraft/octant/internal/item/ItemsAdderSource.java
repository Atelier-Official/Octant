package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** ItemsAdder 适配；ID 使用 {@code itemsadder:命名空间:物品ID}。 */
public final class ItemsAdderSource implements ItemSourceProvider {

    private final Plugin owner;
    private final Class<?> customStack;
    private final Method byItemStack;
    private final Method getInstance;
    private final Method getNamespace;
    private final Method getId;
    private final Method getItemStack;

    public ItemsAdderSource(Plugin owner) throws ReflectiveOperationException {
        this.owner = owner;
        this.customStack = ReflectiveSupport.type(owner, "dev.lone.itemsadder.api.CustomStack");
        this.byItemStack = ReflectiveSupport.method(customStack, "byItemStack", ItemStack.class);
        this.getInstance = ReflectiveSupport.method(customStack, "getInstance", String.class);
        this.getNamespace = ReflectiveSupport.method(customStack, "getNamespace");
        this.getId = ReflectiveSupport.method(customStack, "getId");
        this.getItemStack = ReflectiveSupport.method(customStack, "getItemStack");
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.ITEMSADDER;
    }

    @Override
    public int priority() {
        return 160;
    }

    @Override
    public boolean supports(String namespace) {
        return "itemsadder".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || !ready()) {
            return Optional.empty();
        }
        try {
            Object stack = ReflectiveSupport.invoke(byItemStack, null, item);
            if (!customStack.isInstance(stack)) {
                return Optional.empty();
            }
            String namespace = ReflectiveSupport.text(ReflectiveSupport.invoke(getNamespace, stack));
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(getId, stack));
            if (id.isBlank()) {
                return Optional.empty();
            }
            String key = namespace.isBlank() ? id : namespace + ":" + id;
            return Optional.of(new ItemRef("itemsadder", key, item.getAmount()));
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
            Object stack = ReflectiveSupport.invoke(getInstance, null, ref.id());
            if (stack == null) {
                return Optional.empty();
            }
            return ReflectiveSupport.stack(ReflectiveSupport.invoke(getItemStack, stack));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private boolean ready() {
        return owner.isEnabled();
    }
}
