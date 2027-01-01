package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/** Nexo 适配；ID 使用 {@code nexo:物品ID}。 */
public final class NexoSource implements ItemSourceProvider {

    private final Plugin owner;
    private final Method idFromItem;
    private final Method itemFromId;
    private final Method build;

    public NexoSource(Plugin owner) throws ReflectiveOperationException {
        this.owner = owner;
        Class<?> api = ReflectiveSupport.type(owner, "com.nexomc.nexo.api.NexoItems");
        Class<?> builder = ReflectiveSupport.type(owner, "com.nexomc.nexo.items.ItemBuilder");
        this.idFromItem = ReflectiveSupport.method(api, "idFromItem", ItemStack.class);
        this.itemFromId = ReflectiveSupport.method(api, "itemFromId", String.class);
        this.build = ReflectiveSupport.method(builder, "build");
    }

    @Override
    public ItemSourceKind kind() {
        return ItemSourceKind.NEXO;
    }

    @Override
    public int priority() {
        return 180;
    }

    @Override
    public boolean supports(String namespace) {
        return "nexo".equals(namespace);
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || !ready()) {
            return Optional.empty();
        }
        try {
            String id = ReflectiveSupport.text(ReflectiveSupport.invoke(idFromItem, null, item));
            return id.isBlank() ? Optional.empty() : Optional.of(new ItemRef("nexo", id, item.getAmount()));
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
            Object builder = builder(ref.id());
            return builder == null ? Optional.empty()
                    : ReflectiveSupport.stack(ReflectiveSupport.invoke(build, builder));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /**
     * Nexo 的 entries 键在不同版本可能带或不带 {@code nexo:} 前缀。
     * 先按配置原样查，再补一次前缀/去前缀，避免因为命名空间写法失败。
     */
    private Object builder(String id) throws ReflectiveOperationException {
        Object builder = ReflectiveSupport.invoke(itemFromId, null, id);
        if (builder != null) {
            return builder;
        }
        if (id.startsWith("nexo:")) {
            return ReflectiveSupport.invoke(itemFromId, null, id.substring("nexo:".length()));
        }
        return ReflectiveSupport.invoke(itemFromId, null, "nexo:" + id);
    }

    private boolean ready() {
        return owner.isEnabled();
    }
}
