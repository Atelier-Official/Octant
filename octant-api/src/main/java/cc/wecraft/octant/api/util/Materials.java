package cc.wecraft.octant.api.util;

import org.bukkit.Material;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 配置材质解析与分类。
 *
 * <p>只包装 {@link Material#matchMaterial(String)} 的稳定部分：统一空值、大小写与
 * 命名空间写法，并提供“是否可作物品/方块/空气”和最大堆叠数。找不到材质返回空，
 * 由调用方决定是警告、跳过还是使用默认值。</p>
 */
public final class Materials {

    private Materials() {
    }

    /**
     * 解析材质名；支持 {@code stone}、{@code minecraft:stone} 等写法，找不到返回空。
     */
    public static Optional<Material> match(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String normalized = name.trim();
        Material material = Material.matchMaterial(normalized);
        if (material == null) {
            material = Material.matchMaterial(normalized.toUpperCase(Locale.ROOT));
        }
        return Optional.ofNullable(material);
    }

    /**
     * 解析材质名；找不到时返回给定默认值。
     */
    public static Material matchOr(String name, Material fallback) {
        Objects.requireNonNull(fallback, "fallback");
        return match(name).orElse(fallback);
    }

    /**
     * 是否空气；null 视为空气。
     */
    public static boolean isAir(Material material) {
        return material == null || material.isAir();
    }

    /**
     * 是否可作物品；null 或空气返回 false。
     */
    public static boolean isItem(Material material) {
        return material != null && !material.isAir() && material.isItem();
    }

    /**
     * 是否可作方块；null 或空气返回 false。
     */
    public static boolean isBlock(Material material) {
        return material != null && !material.isAir() && material.isBlock();
    }

    /**
     * 最大堆叠数；不可作物品返回 0。
     */
    public static int maxStackSize(Material material) {
        return isItem(material) ? material.getMaxStackSize() : 0;
    }
}
