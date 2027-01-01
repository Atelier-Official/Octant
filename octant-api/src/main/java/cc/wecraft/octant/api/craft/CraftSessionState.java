package cc.wecraft.octant.api.craft;

/** 炼制会话状态；只有 RUNNING 会占用玩家与工位的串行锁。 */
public enum CraftSessionState {
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED;

    public boolean terminal() {
        return this != RUNNING;
    }
}
