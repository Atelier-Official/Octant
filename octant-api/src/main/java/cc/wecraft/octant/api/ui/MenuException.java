package cc.wecraft.octant.api.ui;

/** 菜单打开失败：玩家离线、行数超出模块上限或容器无法创建。 */
public class MenuException extends RuntimeException {

    public MenuException(String message) {
        super(message);
    }

    public MenuException(String message, Throwable cause) {
        super(message, cause);
    }
}
