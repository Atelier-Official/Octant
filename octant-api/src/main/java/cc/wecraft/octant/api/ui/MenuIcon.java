package cc.wecraft.octant.api.ui;

import java.util.List;
import java.util.Objects;

/**
 * 菜单图标描述，不包含 Bukkit ItemStack。
 *
 * <p>{@code material} 是原版材质键；{@code itemModel} 与 {@code customModelData}
 * 用于把资源包模型挂到菜单图标上。两者都是可选字段：空模型与 0 值保持 1.2.0
 * 的纯材质行为。</p>
 *
 * @param material        材质键，例如 {@code clock}
 * @param name            显示名，允许文本语法
 * @param lore            说明行，允许文本语法
 * @param amount          数量，1..64
 * @param glow            是否附魔光效
 * @param itemModel       资源包物品模型，格式 {@code <namespace>:<path>}；空白表示不写
 * @param customModelData 旧式自定义模型数据；0 表示不写，负数按 0 处理
 */
public record MenuIcon(
        String material,
        String name,
        List<String> lore,
        int amount,
        boolean glow,
        String itemModel,
        int customModelData
) {

    public MenuIcon {
        material = material == null || material.isBlank() ? "stone" : material.trim();
        name = name == null ? "" : name;
        lore = List.copyOf(Objects.requireNonNullElse(lore, List.of()));
        amount = Math.max(1, Math.min(64, amount));
        itemModel = itemModel == null ? "" : itemModel.trim();
        customModelData = Math.max(0, customModelData);
    }

    /**
     * 兼容 1.2.0 / 1.3.0 下游的五参构造；旧二进制继续可链接。
     *
     * <p>模型字段默认为空串与 0，渲染结果与 1.2.0 保持一致。</p>
     */
    public MenuIcon(String material, String name, List<String> lore, int amount, boolean glow) {
        this(material, name, lore, amount, glow, "", 0);
    }

    public static MenuIcon of(String material) {
        return new MenuIcon(material, "", List.of(), 1, false);
    }

    public static MenuIcon named(String material, String name) {
        return new MenuIcon(material, name, List.of(), 1, false);
    }

    public MenuIcon withLore(List<String> lines) {
        return new MenuIcon(material, name, lines, amount, glow, itemModel, customModelData);
    }

    public MenuIcon glowing(boolean value) {
        return new MenuIcon(material, name, lore, amount, value, itemModel, customModelData);
    }

    /**
     * 设置资源包物品模型；空白或 null 清空模型字段。
     */
    public MenuIcon withItemModel(String itemModel) {
        return new MenuIcon(material, name, lore, amount, glow, itemModel, customModelData);
    }

    /**
     * 设置自定义模型数据；负数按 0 归一化。
     */
    public MenuIcon withCustomModelData(int customModelData) {
        return new MenuIcon(material, name, lore, amount, glow, itemModel, customModelData);
    }

    /**
     * 同时设置物品模型与自定义模型数据。
     */
    public MenuIcon withModel(String itemModel, int customModelData) {
        return new MenuIcon(material, name, lore, amount, glow, itemModel, customModelData);
    }
}
