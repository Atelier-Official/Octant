package cc.wecraft.octant.api.work;

/**
 * 读条契约抛出的受检替代异常，携带 {@link WorkReason} 便于业务分支。
 */
public final class WorkException extends RuntimeException {

    private final WorkReason reason;

    public WorkException(WorkReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public WorkException(WorkReason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public WorkReason reason() {
        return reason;
    }
}
