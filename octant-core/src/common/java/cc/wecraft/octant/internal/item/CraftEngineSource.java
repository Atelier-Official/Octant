package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** CraftEngine 适配；ID 使用 {@code craftengine:命名空间:物品ID}。 */
public final class CraftEngineSource implements ItemSourceProvider {

    private final Plugin owner;
    private final Method isCustomItem;
    private final Method getCustomItemId;
    private final Method byId;
    private final Method buildBukkitItem;

    public CraftEngineSource(Plugin owner) throws ReflectiveOperationException {
        this.owner = owner;
        Class<?> api = ReflectiveSupport.type(owner, "net.momirealms.craftengine.bukkit.api.CraftEngineItems");
        Class<?> definition = ReflectiveSupport.type(
                owner, "net.momirealms.craftengine.bukkit.item.BukkitItemDefinition");
        this.isCustomItem = ReflectiveSupport.method(api, "isCustomItem", ItemStack.class);
        this.getCustomItemId = ReflectiveSupport.method(api, "getCustomItemId", ItemStack.class);
        this.byId = ReflectiveSupport.method(api, "byId", String.class);
        this.buildBukkitItem = ReflectiveSupport.method(definition, "buildBukkitItem");
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.CRAFTENGINE;
    }

    @Override
    public int priority() {
        return 150;
    }

    @Override
    public boolean supports(String namespace) {
        return "craftengine".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || !ready()) {
            return Optional.empty();
        }
        try {
            Object custom = ReflectiveSupport.invoke(isCustomItem, null, item);
            if (!Boolean.TRUE.equals(custom)) {
                return Optional.empty();
            }
            String key = ReflectiveSupport.text(ReflectiveSupport.invoke(getCustomItemId, null, item));
            return key.isBlank() ? Optional.empty()
                    : Optional.of(new ItemRef("craftengine", key, item.getAmount()));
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
            Object definition = ReflectiveSupport.invoke(byId, null, ref.id());
            if (definition == null) {
                return Optional.empty();
            }
            return ReflectiveSupport.stack(ReflectiveSupport.invoke(buildBukkitItem, definition));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private boolean ready() {
        return owner.isEnabled();
    }
}
