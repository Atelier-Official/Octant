package cc.wecraft.octant.api.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 菜单构建器：字符矩阵布局 + 图标表 + 点击动作。
 *
 * <p>布局借鉴 YeeCore 的“画格子”配置方式：一行 9 个字符，最多 6 行；
 * 空格表示空槽，其他字符在 {@link #icon(char, MenuIcon)} 中绑定图标。
 * 也可以直接用 {@link #slot(int, MenuIcon, SlotAction)} 指定槽位。</p>
 */
public final class MenuBuilder {

    private final String id;
    private String title;
    private int rows = 3;
    private final List<String> layout = new ArrayList<>();
    private final Map<Character, MenuIcon> icons = new LinkedHashMap<>();
    private final Map<Character, SlotAction> actions = new LinkedHashMap<>();
    private final Map<Integer, MenuSlot> overrides = new LinkedHashMap<>();
    private boolean closeOnOutsideClick = true;
    private MenuPage page = MenuPage.single();

    private MenuBuilder(String id) {
        this.id = id;
    }

    public static MenuBuilder builder(String id) {
        return new MenuBuilder(id);
    }

    public MenuBuilder title(String value) {
        this.title = value;
        return this;
    }

    /** 仅在没有布局行时决定行数；布局行数更多时以布局为准。 */
    public MenuBuilder rows(int value) {
        this.rows = value;
        return this;
    }

    public MenuBuilder layout(String... lines) {
        if (lines != null) {
            for (String line : lines) {
                layout.add(line == null ? "" : line);
            }
        }
        return this;
    }

    public MenuBuilder icon(char symbol, MenuIcon icon) {
        icons.put(symbol, Objects.requireNonNull(icon, "icon"));
        return this;
    }

    public MenuBuilder onClick(char symbol, SlotAction action) {
        actions.put(symbol, action);
        return this;
    }

    /** 直接指定 0 起槽位；用于分页按钮等不依赖字符布局的格子。 */
    public MenuBuilder slot(int index, MenuIcon icon, SlotAction action) {
        overrides.put(index, new MenuSlot(index, icon, action));
        return this;
    }

    public MenuBuilder closeOnOutsideClick(boolean value) {
        this.closeOnOutsideClick = value;
        return this;
    }

    /** 写入分页元数据；内容槽位仍由 {@link MenuPages#place} 或 slot() 填充。 */
    public MenuBuilder page(int page, int pages, int pageSize) {
        this.page = new MenuPage(page, pages, pageSize);
        return this;
    }

    public MenuDefinition build() {
        if (layout.size() > 6) {
            throw new IllegalArgumentException("menu layout supports at most 6 rows");
        }
        for (int row = 0; row < layout.size(); row++) {
            String line = layout.get(row);
            if (line.length() != 9) {
                throw new IllegalArgumentException(
                        "menu layout row " + (row + 1) + " must be 9 chars, got " + line.length());
            }
        }
        int resolvedRows = Math.max(rows, layout.size());
        if (resolvedRows < 1 || resolvedRows > 6) {
            throw new IllegalArgumentException("menu rows must be 1..6, got " + resolvedRows);
        }
        int size = resolvedRows * 9;
        MenuSlot[] grid = new MenuSlot[size];
        for (int row = 0; row < layout.size(); row++) {
            String line = layout.get(row);
            for (int column = 0; column < 9; column++) {
                char symbol = line.charAt(column);
                if (symbol == ' ') {
                    continue;
                }
                MenuIcon icon = icons.get(symbol);
                if (icon != null) {
                    grid[row * 9 + column] = new MenuSlot(
                            row * 9 + column, icon, actions.get(symbol));
                }
            }
        }
        for (Map.Entry<Integer, MenuSlot> entry : overrides.entrySet()) {
            int index = entry.getKey();
            if (index < 0 || index >= size) {
                throw new IllegalArgumentException(
                        "menu slot " + index + " outside 0.." + (size - 1));
            }
            grid[index] = entry.getValue();
        }
        List<MenuSlot> slots = new ArrayList<>();
        for (MenuSlot slot : grid) {
            if (slot != null) {
                slots.add(slot);
            }
        }
        return new MenuDefinition(id, title, resolvedRows, slots, closeOnOutsideClick, page);
    }
}
