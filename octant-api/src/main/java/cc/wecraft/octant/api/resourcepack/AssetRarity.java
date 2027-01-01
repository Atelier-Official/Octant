package cc.wecraft.octant.api.resourcepack;

import java.util.Locale;

/**
 * 物品稀有度与 v1 视觉规范中的代表色。
 *
 * <p>颜色用于 contact sheet、卡片边框、稀有度徽章与后续 UI 皮肤；具体色值
 * 见 {@code docs/42-视觉规范.md}。颜色是展示层约定，不参与玩法数值计算。</p>
 */
public enum AssetRarity {

    COMMON("普通", "#BFC4CC"),
    UNCOMMON("精良", "#4CAF50"),
    RARE("稀有", "#3B82F6"),
    EPIC("史诗", "#A855F7"),
    LEGENDARY("传说", "#F59E0B");

    private final String displayName;
    private final String color;

    AssetRarity(String displayName, String color) {
        this.displayName = displayName;
        this.color = color;
    }

    /** 中文展示名。 */
    public String displayName() {
        return displayName;
    }

    /** v1 规范色值，固定为 {@code #RRGGBB} 大写十六进制。 */
    public String color() {
        return color;
    }

    /**
     * 解析清单里的稀有度文本（大小写不敏感，自动去空白）。
     *
     * @throws IllegalArgumentException 为空或不在枚举范围内
     */
    public static AssetRarity parse(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("rarity must not be blank");
        }
        try {
            return valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("unknown rarity: " + raw
                    + " (expected common/uncommon/rare/epic/legendary)");
        }
    }
}
