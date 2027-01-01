package cc.wecraft.octant.api.ui;

import java.util.Objects;

/**
 * 一个已编译的菜单位置。
 *
 * @param index  0 起的槽位，范围由菜单行数决定
 * @param icon   图标
 * @param action 可选点击回调；为空时只展示
 */
public record MenuSlot(int index, MenuIcon icon, SlotAction action) {

    public MenuSlot {
        if (index < 0 || index >= 54) {
            throw new IllegalArgumentException("menu slot index out of range: " + index);
        }
        Objects.requireNonNull(icon, "icon");
    }
}
