package cc.wecraft.octant.api.item;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 面向业务物品的流式构建器。
 *
 * <p>用于技能图标、活动奖励、菜单占位与 PDC 标记物品：把“新建物品、取 meta、
 * 改名、写 lore、加附魔、写标签”的样板代码收成一次链式调用。带来源的稳定物品
 * 仍应使用 {@link ItemRef} + {@link ItemService}；本类不解析来源、不访问注册表。</p>
 *
 * <p>构建器内部持有一份克隆与一份 {@link ItemMeta}，所有修改只作用于内部副本；
 * {@link #build()} 每次返回新的克隆，调用方可以安全地继续修改构建器。显示名与
 * lore 使用服务端原生的字符串接口，颜色码由调用方或 {@code api.text} 处理。</p>
 */
public final class ItemBuilder {

    private final ItemStack stack;
    private final ItemMeta meta;

    private ItemBuilder(ItemStack stack) {
        this.stack = stack;
        this.meta = stack.getItemMeta();
    }

    /**
     * 以 1 个指定材质创建构建器。
     *
     * @throws IllegalArgumentException 材质为空或空气
     */
    public static ItemBuilder of(Material material) {
        return of(material, 1);
    }

    /**
     * 以指定材质与数量创建构建器；数量必须在 1..64。
     *
     * @throws IllegalArgumentException 材质为空/空气，或数量越界
     */
    public static ItemBuilder of(Material material, int amount) {
        Objects.requireNonNull(material, "material");
        if (material.isAir()) {
            throw new IllegalArgumentException("cannot build air");
        }
        if (!material.isItem()) {
            throw new IllegalArgumentException("material is not an item: " + material);
        }
        if (amount < 1 || amount > 64) {
            throw new IllegalArgumentException("amount must be 1..64, got " + amount);
        }
        return new ItemBuilder(new ItemStack(material, amount));
    }

    /**
     * 克隆一个已有物品继续构建。
     *
     * @throws IllegalArgumentException 物品为空或空气
     * @throws IllegalStateException    物品类型没有 ItemMeta
     */
    public static ItemBuilder copyOf(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        if (ItemStacks.isAir(stack)) {
            throw new IllegalArgumentException("cannot build air");
        }
        ItemStack copy = stack.clone();
        if (copy.getItemMeta() == null) {
            throw new IllegalStateException("item type has no ItemMeta: " + copy.getType());
        }
        return new ItemBuilder(copy);
    }

    /**
     * 设置数量；必须在 1..64。不按材质最大堆叠数裁剪。
     */
    public ItemBuilder amount(int amount) {
        if (amount < 1 || amount > 64) {
            throw new IllegalArgumentException("amount must be 1..64, got " + amount);
        }
        stack.setAmount(amount);
        return this;
    }

    /**
     * 设置显示名；传 null 会清除显示名。颜色码按服务端原生字符串处理。
     */
    public ItemBuilder name(String name) {
        meta().setDisplayName(name);
        return this;
    }

    /**
     * 设置 lore；传 null 或空集合会清除 lore。列表项不能为 null。
     */
    public ItemBuilder lore(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            meta().setLore(null);
            return this;
        }
        List<String> copy = new ArrayList<>(lines.size());
        for (String line : lines) {
            copy.add(Objects.requireNonNull(line, "lore line"));
        }
        meta().setLore(copy);
        return this;
    }

    /**
     * 设置 lore；空数组会清除 lore。行内容不能为 null。
     */
    public ItemBuilder lore(String... lines) {
        Objects.requireNonNull(lines, "lines");
        return lore(Arrays.asList(lines));
    }

    /**
     * 在现有 lore 后追加行；空数组不改变当前 lore。
     */
    public ItemBuilder addLore(String... lines) {
        Objects.requireNonNull(lines, "lines");
        if (lines.length == 0) {
            return this;
        }
        List<String> current = meta().getLore();
        List<String> merged = current == null ? new ArrayList<>() : new ArrayList<>(current);
        for (String line : lines) {
            merged.add(Objects.requireNonNull(line, "lore line"));
        }
        meta().setLore(merged);
        return this;
    }

    /**
     * 添加附魔；忽略原版适用性限制，便于给菜单图标加发光效果。
     */
    public ItemBuilder enchant(Enchantment enchantment, int level) {
        Objects.requireNonNull(enchantment, "enchantment");
        if (level < 1) {
            throw new IllegalArgumentException("enchantment level must be >= 1");
        }
        meta().addEnchant(enchantment, level, true);
        return this;
    }

    /**
     * 添加物品隐藏标志；空数组不改变当前标志。
     */
    public ItemBuilder flags(ItemFlag... flags) {
        Objects.requireNonNull(flags, "flags");
        if (flags.length == 0) {
            return this;
        }
        for (ItemFlag flag : flags) {
            Objects.requireNonNull(flag, "flag");
        }
        meta().addItemFlags(flags);
        return this;
    }

    /**
     * 设置不可破坏标记。
     */
    public ItemBuilder unbreakable(boolean unbreakable) {
        meta().setUnbreakable(unbreakable);
        return this;
    }

    /**
     * 设置自定义模型数据；负数拒绝。
     */
    @SuppressWarnings("deprecation")
    public ItemBuilder customModelData(int data) {
        if (data < 0) {
            throw new IllegalArgumentException("custom model data must be >= 0");
        }
        meta().setCustomModelData(data);
        return this;
    }

    /**
     * 设置资源包物品模型，格式 {@code <namespace>:<path>}；null 或空白清除。
     *
     * <p>与 {@code MenuIcon} 渲染路径的宽容降级不同，这里是调用方明确构造物品：
     * 非法 key 抛 {@link IllegalArgumentException}；运行期服务端缺少
     * {@code ItemMeta#setItemModel(NamespacedKey)} 时抛
     * {@link IllegalStateException}，不静默吞成空模型。</p>
     */
    public ItemBuilder itemModel(String itemModel) {
        if (itemModel == null || itemModel.isBlank()) {
            applyItemModel(null);
            return this;
        }
        applyItemModel(parseItemModel(itemModel));
        return this;
    }

    /**
     * 设置资源包物品模型；传 null 清除。
     *
     * @throws IllegalStateException 运行期服务端不支持 {@code item_model}
     */
    public ItemBuilder itemModel(NamespacedKey model) {
        applyItemModel(model);
        return this;
    }

    /**
     * 严格解析 {@code <namespace>:<path>}；不允省略命名空间，输入统一小写。
     */
    static NamespacedKey parseItemModel(String raw) {
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0 || colon != trimmed.lastIndexOf(':') || colon >= trimmed.length() - 1) {
            throw new IllegalArgumentException("item model must be <namespace>:<path>, got " + raw);
        }
        NamespacedKey key;
        try {
            key = NamespacedKey.fromString(trimmed.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("invalid item model: " + raw, error);
        }
        if (key == null) {
            throw new IllegalArgumentException("invalid item model: " + raw);
        }
        return key;
    }

    private void applyItemModel(NamespacedKey model) {
        try {
            meta().setItemModel(model);
        } catch (LinkageError error) {
            throw new IllegalStateException("ItemMeta#setItemModel(NamespacedKey) is unavailable on server "
                    + serverVersion() + "; item_model requires Minecraft 1.21.4+ / 26.x", error);
        }
    }

    private static String serverVersion() {
        try {
            return Bukkit.getServer() == null ? "unknown" : Bukkit.getServer().getBukkitVersion();
        } catch (RuntimeException | LinkageError ignored) {
            return "unknown";
        }
    }

    /**
     * 写入 PDC 字符串标签；值不能为 null。
     */
    public ItemBuilder tag(NamespacedKey key, String value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        meta().getPersistentDataContainer().set(key, PersistentDataType.STRING, value);
        return this;
    }

    /**
     * 生成最终物品；返回克隆，构建器可继续复用。
     */
    public ItemStack build() {
        if (meta != null) {
            stack.setItemMeta(meta);
        }
        return stack.clone();
    }

    private ItemMeta meta() {
        if (meta == null) {
            throw new IllegalStateException("item type has no ItemMeta: " + stack.getType());
        }
        return meta;
    }
}
