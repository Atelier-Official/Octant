package cc.wecraft.octant.api.ui;

import java.util.Objects;

/**
 * 单个菜单条目：图标 + 可选点击动作。
 *
 * <p>分页器只负责把条目切成页并放进内容槽位；点击后翻页、打开详情等
 * 业务动作仍由调用方决定，避免把“第几页”写死在框架里。</p>
 */
public record MenuEntry(MenuIcon icon, SlotAction action) {

    public MenuEntry {
        Objects.requireNonNull(icon, "icon");
    }

    public MenuEntry(MenuIcon icon) {
        this(icon, null);
    }
}
