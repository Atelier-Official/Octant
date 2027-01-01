package cc.wecraft.octant.api.ui;

/**
 * 菜单分页元数据。
 *
 * @param page     当前页码，从 1 开始
 * @param pages    总页数，至少 1
 * @param pageSize 每页内容槽位数，1..54
 */
public record MenuPage(int page, int pages, int pageSize) {

    public MenuPage {
        pages = Math.max(1, pages);
        pageSize = Math.max(1, Math.min(54, pageSize));
        page = Math.max(1, Math.min(pages, page));
    }

    public static MenuPage single() {
        return new MenuPage(1, 1, 1);
    }

    public boolean hasPrevious() {
        return page > 1;
    }

    public boolean hasNext() {
        return page < pages;
    }

    public int offset() {
        return (page - 1) * pageSize;
    }
}
