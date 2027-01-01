package cc.wecraft.octant.api.ui;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 编译后的菜单定义：标题、行数、固定槽位与分页元数据。
 *
 * <p>字符矩阵已在 {@link MenuBuilder} 里解析成槽位；运行时不再做布局计算。
 * 定义不可变，可由多个玩家共享；每个玩家各自持有 {@link MenuSession}。</p>
 *
 * @param id                 技能/菜单标识
 * @param title              标题，允许文本语法
 * @param rows               1..6 行，每行 9 格
 * @param slots              已解析的槽位，按 index 升序
 * @param closeOnOutsideClick 点击容器外是否关闭
 * @param page               当前页与总页数元数据
 */
public record MenuDefinition(
        String id,
        String title,
        int rows,
        List<MenuSlot> slots,
        boolean closeOnOutsideClick,
        MenuPage page
) {

    public MenuDefinition {
        Objects.requireNonNull(id, "id");
        id = id.trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("menu id must not be blank");
        }
        title = title == null || title.isBlank() ? id : title;
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("menu rows must be 1..6, got " + rows);
        }
        slots = List.copyOf(slots == null ? List.of() : slots);
        page = page == null ? MenuPage.single() : page;
    }

    /** 兼容无分页元数据的旧调用。 */
    public MenuDefinition(
            String id,
            String title,
            int rows,
            List<MenuSlot> slots,
            boolean closeOnOutsideClick) {
        this(id, title, rows, slots, closeOnOutsideClick, MenuPage.single());
    }

    /** 槽位上限，供构建器与渲染器共用。 */
    public int size() {
        return rows * 9;
    }

    public Optional<MenuSlot> slot(int index) {
        for (MenuSlot slot : slots) {
            if (slot.index() == index) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }
}
