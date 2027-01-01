package cc.wecraft.octant.internal.action;

import java.util.List;
import java.util.Locale;

/**
 * 内置触发器的唯一名单与别名归一化。
 *
 * <p>配置层面向 MMOItems 习惯使用 {@code on-left-click} 等键；Octant 内部
 * 统一使用去掉 {@code on-} 前缀的短名。别名只在这一层转换，执行器、编译器和
 * 注册表都只看短名，避免同一触发器出现两套字符串。</p>
 */
public final class ActionTriggerTypes {

    /** 16 个内置触发器（6 个 P2 基础触发器 + 10 个 P4 物品事件）。 */
    public static final List<String> BUILTIN = List.of(
            "left-click",
            "right-click",
            "right-click-entity",
            "attack",
            "block-break",
            "block-place",
            "item-break",
            "consume",
            "drop",
            "pickup",
            "swap-to-mainhand",
            "swap-to-offhand",
            "sneak",
            "timer",
            "damage",
            "interact-block");

    private ActionTriggerTypes() {
    }

    public static String canonical(String raw) {
        if (raw == null || raw.isBlank()) {
            return "none";
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "on-left-click", "on-leftclick" -> "left-click";
            case "on-right-click", "on-rightclick" -> "right-click";
            case "on-right-click-entity", "on-rightclick-entity" -> "right-click-entity";
            case "on-attack", "on-hit" -> "attack";
            case "on-block-break", "on-break" -> "block-break";
            case "on-block-place", "on-place" -> "block-place";
            case "on-item-break" -> "item-break";
            case "on-consume", "on-eat", "on-drink" -> "consume";
            case "on-drop" -> "drop";
            case "on-pickup" -> "pickup";
            case "on-swap-to-mainhand", "on-swap-mainhand" -> "swap-to-mainhand";
            case "on-swap-to-offhand", "on-swap-offhand" -> "swap-to-offhand";
            case "on-sneak" -> "sneak";
            case "on-timer" -> "timer";
            case "on-damage" -> "damage";
            case "on-interact-block" -> "interact-block";
            default -> value;
        };
    }

    /** 配置兼容键：短名本身，以及 MMOItems 风格的 {@code on-} 前缀。 */
    public static String configAlias(String canonical) {
        return "on-" + canonical;
    }
}
