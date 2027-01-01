package cc.wecraft.octant.api.ui;

import java.util.Map;
import java.util.UUID;

/**
 * 一个玩家当前打开的菜单会话。
 *
 * <p>会话不持有 Bukkit Inventory；关闭、刷新都通过 {@link MenuService} 或本接口
 * 的便捷方法完成，便于后续替换渲染后端。</p>
 */
public interface MenuSession {

    UUID playerId();

    String menuId();

    Map<String, String> args();

    /** 当前页码，从 1 开始；首版固定为 1，分页菜单后续接入。 */
    int page();

    /** 重新渲染当前容器的内容，不重新打开。 */
    void refresh();

    /** 关闭并清理会话。 */
    void close();
}
