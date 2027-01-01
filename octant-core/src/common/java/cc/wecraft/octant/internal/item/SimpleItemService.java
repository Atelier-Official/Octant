package cc.wecraft.octant.internal.item;

import cc.wecraft.octant.api.item.GiveResult;
import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.item.ItemService;
import cc.wecraft.octant.api.item.ItemSourceKind;
import cc.wecraft.octant.api.item.ItemSourceProvider;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 物品服务的默认实现。
 *
 * <p>provider 按优先级从高到低排列；识别时先问自定义来源，最后才回退原版。
 * 每个 provider 的异常都在本类收口，业务层只看到空结果或 false。</p>
 */
public final class SimpleItemService implements ItemService {

    private static final Comparator<ItemSourceProvider> ORDER =
            Comparator.comparingInt(ItemSourceProvider::priority).reversed();

    private final Logger logger;
    private final CopyOnWriteArrayList<ItemSourceProvider> providers = new CopyOnWriteArrayList<>();

    public SimpleItemService(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public Optional<ItemRef> resolve(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        ItemRef ref;
        try {
            ref = ItemRef.parse(key);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
        for (ItemSourceProvider provider : providers) {
            if (provider.supports(ref.namespace())) {
                return Optional.of(ref);
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<ItemRef> identify(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return Optional.empty();
        }
        for (ItemSourceProvider provider : providers) {
            try {
                Optional<ItemRef> identified = provider.identify(item);
                if (identified != null && identified.isPresent()) {
                    return identified;
                }
            } catch (RuntimeException error) {
                logger.log(Level.FINE, "Item source " + provider.kind() + " failed to identify", error);
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<ItemStack> create(ItemRef ref) {
        if (ref == null || ref.amount() < 1) {
            return Optional.empty();
        }
        for (ItemSourceProvider provider : providers) {
            if (!provider.supports(ref.namespace())) {
                continue;
            }
            try {
                Optional<ItemStack> created = provider.create(ref);
                if (created == null || created.isEmpty()) {
                    continue;
                }
                ItemStack stack = created.get().clone();
                stack.setAmount(ref.amount());
                return Optional.of(stack);
            } catch (RuntimeException error) {
                logger.log(Level.FINE, "Item source " + provider.kind() + " failed to create "
                        + ref.key(), error);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean give(UUID playerId, ItemRef ref) {
        return giveResult(playerId, ref).success();
    }

    @Override
    public GiveResult giveResult(UUID playerId, ItemRef ref) {
        if (ref == null) {
            throw new IllegalArgumentException("ref must not be null");
        }
        Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
        if (player == null) {
            return GiveResult.failed(ref);
        }
        Optional<ItemStack> created = create(ref);
        if (created.isEmpty()) {
            return GiveResult.failed(ref);
        }
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(created.get());
        int dropped = 0;
        for (ItemStack leftover : leftovers.values()) {
            if (leftover == null || leftover.getAmount() <= 0) {
                continue;
            }
            dropped += leftover.getAmount();
            player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
        int delivered = Math.max(0, ref.amount() - dropped);
        return GiveResult.of(ref, delivered, dropped);
    }

    @Override
    public boolean take(UUID playerId, ItemRef ref) {
        Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
        if (player == null || ref == null || ref.amount() < 1) {
            return false;
        }
        ItemStack[] contents = player.getInventory().getContents();
        int available = 0;
        for (ItemStack stack : contents) {
            if (!sameItem(stack, ref)) {
                continue;
            }
            available += stack.getAmount();
        }
        if (available < ref.amount()) {
            // 整单失败：先统计再修改，避免部分扣除后业务状态无法回滚。
            return false;
        }

        int remaining = ref.amount();
        for (int index = 0; index < contents.length && remaining > 0; index++) {
            ItemStack stack = contents[index];
            if (!sameItem(stack, ref)) {
                continue;
            }
            int remove = Math.min(remaining, stack.getAmount());
            if (remove >= stack.getAmount()) {
                player.getInventory().setItem(index, null);
            } else {
                ItemStack copy = stack.clone();
                copy.setAmount(stack.getAmount() - remove);
                player.getInventory().setItem(index, copy);
            }
            remaining -= remove;
        }
        return remaining == 0;
    }

    @Override
    public String displayName(ItemRef ref) {
        if (ref == null) {
            return "";
        }
        Optional<ItemStack> created = create(ref);
        if (created.isEmpty()) {
            return ref.id();
        }
        ItemMeta meta = created.get().getItemMeta();
        if (meta == null) {
            return ref.id();
        }
        if (!meta.hasDisplayName()) {
            return ref.id();
        }
        return ChatColor.stripColor(meta.getDisplayName());
    }

    @Override
    public List<ItemSourceKind> sources() {
        List<ItemSourceKind> kinds = new ArrayList<>();
        for (ItemSourceProvider provider : providers) {
            if (!kinds.contains(provider.kind())) {
                kinds.add(provider.kind());
            }
        }
        return List.copyOf(kinds);
    }

    @Override
    public void register(ItemSourceProvider provider) {
        registerProvider(provider);
    }

    /** provider 装配使用的方法；与公开 register 的语义一致，但便于模块链式调用。 */
    private void registerProvider(ItemSourceProvider provider) {
        Objects.requireNonNull(provider, "provider");
        for (ItemSourceProvider existing : providers) {
            if (existing.kind() == provider.kind()
                    && existing.getClass().equals(provider.getClass())) {
                return;
            }
        }
        providers.add(provider);
        providers.sort(ORDER);
    }

    /** 模块判断某来源是否已经装配，避免 ServerLoadEvent 重入时重复注册。 */
    public boolean hasKind(ItemSourceKind kind) {
        for (ItemSourceProvider provider : providers) {
            if (provider.kind() == kind) {
                return true;
            }
        }
        return false;
    }

    private boolean sameItem(ItemStack stack, ItemRef ref) {
        if (stack == null || stack.getType() == Material.AIR) {
            return false;
        }
        Optional<ItemRef> identified = identify(stack);
        return identified.isPresent() && ref.sameItem(identified.get());
    }

    /** 供模块日志使用。 */
    public Collection<ItemSourceProvider> providers() {
        return List.copyOf(providers);
    }
}
