package cc.wecraft.octant.api.tx;

/**
 * 事务失败，携带结构化原因；不用于代替返回值做正常分支。
 *
 * <p>资源不足时可带 {@code resourceKey}/{@code required}/{@code available}，
 * 业务能直接提示「缺 2 个下界疣」，而不是泛化的 {@code MISSING_ITEM}。</p>
 */
public final class TxException extends RuntimeException {

    private final TxReason reason;
    private final String resourceKey;
    private final double required;
    private final double available;

    public TxException(TxReason reason, String message) {
        this(reason, message, "", 0, 0, null);
    }

    public TxException(TxReason reason, String message, Throwable cause) {
        this(reason, message, "", 0, 0, cause);
    }

    public TxException(TxReason reason, String message, String resourceKey,
                       double required, double available) {
        this(reason, message, resourceKey, required, available, null);
    }

    public TxException(TxReason reason, String message, String resourceKey,
                       double required, double available, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.resourceKey = resourceKey == null ? "" : resourceKey;
        this.required = required;
        this.available = available;
    }

    public TxReason reason() {
        return reason;
    }

    /** 资源键；非资源不足类失败时为空串。 */
    public String resourceKey() {
        return resourceKey;
    }

    /** 需要的数量；未知时为 0。 */
    public double required() {
        return required;
    }

    /** 可用数量；未知时为 0。 */
    public double available() {
        return available;
    }
}
