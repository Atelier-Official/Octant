package cc.wecraft.octant.api.craft;

/** 炼制 API 的结构化失败原因。 */
public final class CraftException extends RuntimeException {

    public enum Reason {
        RECIPE_NOT_FOUND,
        RECIPE_LOCKED,
        RECIPE_TOO_LONG,
        QUOTE_UNKNOWN,
        QUOTE_EXPIRED,
        BUSY,
        SESSION_NOT_FOUND,
        SESSION_NOT_RUNNING,
        SESSION_NOT_READY,
        TRANSACTION_FAILED,
        SERVICE_CLOSED
    }

    private final Reason reason;

    public CraftException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public CraftException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
