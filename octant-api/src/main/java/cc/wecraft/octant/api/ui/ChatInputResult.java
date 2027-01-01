package cc.wecraft.octant.api.ui;

/**
 * 一次聊天输入的结果。
 *
 * @param success 是否拿到有效文本
 * @param text    提交的纯文本，失败时为空字符串
 * @param reason  结束原因
 */
public record ChatInputResult(boolean success, String text, Reason reason) {

    public enum Reason {
        SUBMITTED,
        CANCELLED,
        TIMEOUT,
        PLAYER_OFFLINE
    }

    public ChatInputResult {
        text = text == null ? "" : text;
    }

    public static ChatInputResult submitted(String text) {
        return new ChatInputResult(true, text, Reason.SUBMITTED);
    }

    public static ChatInputResult cancelled() {
        return new ChatInputResult(false, "", Reason.CANCELLED);
    }

    public static ChatInputResult timeout() {
        return new ChatInputResult(false, "", Reason.TIMEOUT);
    }

    public static ChatInputResult offline() {
        return new ChatInputResult(false, "", Reason.PLAYER_OFFLINE);
    }
}
