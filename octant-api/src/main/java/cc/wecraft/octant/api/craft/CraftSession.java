package cc.wecraft.octant.api.craft;

import java.util.UUID;

/** 只读炼制会话视图；状态迁移由 CraftService 驱动。 */
public interface CraftSession {

    UUID id();

    CraftQuote quote();

    default UUID playerId() {
        return quote().playerId();
    }

    default String station() {
        return quote().recipe().station();
    }

    CraftSessionState state();

    /** 0..1；取消/失败后保留终止时进度。 */
    double progress();

    /** 成功掷出的品质；尚未掷骰时为空字符串。 */
    String quality();

    /** 失败或回滚异常摘要；无异常时为空字符串。 */
    String failure();
}
