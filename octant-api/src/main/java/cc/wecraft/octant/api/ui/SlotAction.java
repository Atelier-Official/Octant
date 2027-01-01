package cc.wecraft.octant.api.ui;

/**
 * 菜单点击回调。
 *
 * <p>在主线程调用；回调里可以直接改业务状态或调用 {@link MenuSession#refresh()}。
 * 抛出异常会被 UI 模块捕获并记录，不会把服务端事件线程带崩。</p>
 */
@FunctionalInterface
public interface SlotAction {

    void onClick(MenuSession session, MenuClick click);
}
