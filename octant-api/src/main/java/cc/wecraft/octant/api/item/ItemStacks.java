package cc.wecraft.octant.api.item;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.Objects;
import java.util.Optional;

/**
 * {@link ItemStack} 的空值、数量和 PDC 字符串标签工具。
 *
 * <p>面向“业务自己构造的物品堆”：技能生成的火焰、活动奖励、菜单图标等。
 * 带来源的稳定物品仍优先使用 {@link ItemRef} + {@link ItemService}；本类
 * 不解析来源、不访问注册表，只保证空值安全与克隆语义。</p>
 *
 * <p>所有写入方法都返回克隆，不修改传入的物品堆；读取方法不修改物品。
 * PDC 只暴露字符串类型，复杂结构由业务自己序列化后写入。</p>
 */
public final class ItemStacks {

    private static final ItemStack AIR = new ItemStack(Material.AIR);

    private ItemStacks() {
    }

    /**
     * 是否为空：null、{@link Material#AIR}、{@link Material#CAVE_AIR}、
     * {@link Material#VOID_AIR} 都按空处理。
     */
    public static boolean isAir(ItemStack stack) {
        if (stack == null) {
            return true;
        }
        Material type = stack.getType();
        return type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
    }

    /**
     * 数量；空物品返回 0。
     */
    public static int amount(ItemStack stack) {
        return isAir(stack) ? 0 : stack.getAmount();
    }

    /**
     * 安全克隆；空物品返回一个空气堆而不是 null。
     */
    public static ItemStack copyOf(ItemStack stack) {
        return isAir(stack) ? AIR.clone() : stack.clone();
    }

    /**
     * 返回指定数量的克隆；空物品或 {@code amount <= 0} 返回空气堆。
     *
     * <p>不按最大堆叠数裁剪，仓库/展示等场景可以保留大于 64 的数量。</p>
     */
    public static ItemStack withAmount(ItemStack stack, int amount) {
        if (isAir(stack) || amount <= 0) {
            return AIR.clone();
        }
        ItemStack result = stack.clone();
        result.setAmount(amount);
        return result;
    }

    /**
     * 忽略数量比较两个物品是否同种；任一为空返回 false。
     *
     * <p>底层用 {@link ItemStack#isSimilar(ItemStack)}，因此附魔、耐久、
     * 显示名与 PDC 都参与比较。</p>
     */
    public static boolean matches(ItemStack stack, ItemStack prototype) {
        return !isAir(stack) && !isAir(prototype) && stack.isSimilar(prototype);
    }

    /**
     * 读取 PDC 字符串标签；空物品、没有 meta 或键不存在返回空。
     */
    public static Optional<String> tag(ItemStack stack, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        if (isAir(stack)) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        if (!meta.getPersistentDataContainer().has(key, PersistentDataType.STRING)) {
            return Optional.empty();
        }
        return Optional.ofNullable(
                meta.getPersistentDataContainer().get(key, PersistentDataType.STRING));
    }

    /**
     * 是否带有指定 PDC 字符串标签。
     */
    public static boolean hasTag(ItemStack stack, NamespacedKey key) {
        return tag(stack, key).isPresent();
    }

    /**
     * 返回写入字符串标签后的克隆；原物品不变。
     *
     * @throws IllegalArgumentException 物品为空
     * @throws IllegalStateException    物品类型没有 ItemMeta
     */
    public static ItemStack withTag(ItemStack stack, NamespacedKey key, String value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        ItemStack result = requireMeta(stack);
        ItemMeta meta = result.getItemMeta();
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, value);
        result.setItemMeta(meta);
        return result;
    }

    /**
     * 返回移除指定标签后的克隆；键本来不存在时也返回克隆。
     */
    public static ItemStack withoutTag(ItemStack stack, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        if (isAir(stack)) {
            throw new IllegalArgumentException("cannot tag air");
        }
        ItemStack result = stack.clone();
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return result;
        }
        meta.getPersistentDataContainer().remove(key);
        result.setItemMeta(meta);
        return result;
    }

    private static ItemStack requireMeta(ItemStack stack) {
        if (isAir(stack)) {
            throw new IllegalArgumentException("cannot tag air");
        }
        ItemStack result = stack.clone();
        if (result.getItemMeta() == null) {
            throw new IllegalStateException("item type has no ItemMeta: " + result.getType());
        }
        return result;
    }
}
