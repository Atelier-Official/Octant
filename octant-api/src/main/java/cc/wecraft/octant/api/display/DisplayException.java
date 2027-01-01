package cc.wecraft.octant.api.display;

/**
 * 展示契约抛出的运行时异常，携带 {@link DisplayReason} 便于业务分支。
 */
public final class DisplayException extends RuntimeException {

    private final DisplayReason reason;

    public DisplayException(DisplayReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public DisplayException(DisplayReason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public DisplayReason reason() {
        return reason;
    }
}
