package cc.wecraft.octant.api.ui;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 菜单服务：打开、关闭、查询与刷新。
 *
 * <p>只允许主线程调用。打开同一玩家已有会话时，旧会话先关闭；关闭会触发
 * 容器关闭事件但不会重复回调业务。</p>
 */
public interface MenuService {

    /**
     * 打开菜单并返回会话。
     *
     * @throws MenuException 玩家离线、菜单行数超过模块上限或容器创建失败
     */
    MenuSession open(UUID playerId, MenuDefinition menu, Map<String, String> args);

    default MenuSession open(UUID playerId, MenuDefinition menu) {
        return open(playerId, menu, Map.of());
    }

    Optional<MenuSession> session(UUID playerId);

    /** 关闭指定玩家当前菜单；没有会话返回 false。 */
    boolean close(UUID playerId);

    /** 重新渲染当前会话；没有会话返回 false。 */
    boolean refresh(UUID playerId);

    /** 关闭全部会话，用于模块卸载。 */
    void closeAll();
}
