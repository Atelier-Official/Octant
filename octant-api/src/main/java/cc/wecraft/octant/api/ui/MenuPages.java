package cc.wecraft.octant.api.ui;

import java.util.List;
import java.util.Objects;

/**
 * 分页内容切片：把条目按页大小放进指定槽位，并顺手写入页码元数据。
 *
 * <p>不生成上一页/下一页按钮，因为不同菜单的按钮槽位、图标与权限不同；
 * 调用方用 {@link MenuSession#page()} 和 {@link MenuPage#hasPrevious()} 决定
 * 是否显示导航，再自行绑定 {@link SlotAction}。</p>
 */
public final class MenuPages {

    private MenuPages() {
    }

    public static int pages(int itemCount, int pageSize) {
        int size = Math.max(1, Math.min(54, pageSize));
        return Math.max(1, (Math.max(0, itemCount) + size - 1) / size);
    }

    /**
     * 把当前页条目放到内容槽位里，并返回同一个 builder 便于链式 build。
     *
     * <p>页越界会被夹到合法范围；槽位重复、槽位数量不足不报错，只按顺序填充。
     * 这适合“布局固定、条目数量变化”的配方/仓库/图鉴列表。</p>
     */
    public static MenuBuilder place(
            MenuBuilder builder,
            List<Integer> contentSlots,
            List<MenuEntry> entries,
            int page,
            int pageSize) {
        Objects.requireNonNull(builder, "builder");
        List<Integer> slots = List.copyOf(contentSlots == null ? List.of() : contentSlots);
        List<MenuEntry> items = List.copyOf(entries == null ? List.of() : entries);
        int size = Math.max(1, Math.min(54, pageSize));
        int totalPages = pages(items.size(), size);
        int safePage = Math.max(1, Math.min(totalPages, page));
        int from = (safePage - 1) * size;
        int limit = Math.min(slots.size(), size);
        for (int index = 0; index < limit; index++) {
            int itemIndex = from + index;
            if (itemIndex >= items.size()) {
                break;
            }
            MenuEntry entry = items.get(itemIndex);
            int slot = slots.get(index);
            builder.slot(slot, entry.icon(), entry.action());
        }
        builder.page(safePage, totalPages, size);
        return builder;
    }
}
