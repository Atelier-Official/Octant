package cc.wecraft.octant.api.ui;

/**
 * 菜单点击语义。
 *
 * <p>把 Bukkit 的 ClickType 收窄成业务真正会区分的四种组合；数字键、双击、
 * 中键等归入 {@link #OTHER}，避免菜单代码被平台枚举绑架。</p>
 */
public enum MenuClick {
    LEFT,
    RIGHT,
    SHIFT_LEFT,
    SHIFT_RIGHT,
    OTHER
}
