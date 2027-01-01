package cc.wecraft.octant.api.work;

/**
 * 读条会话状态。
 *
 * <p>框架只负责推进与取消；{@link #FAILED} 由业务显式标记，框架不自行判定失败。</p>
 */
public enum WorkState {

    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED;

    public boolean terminal() {
        return this != RUNNING;
    }
}
