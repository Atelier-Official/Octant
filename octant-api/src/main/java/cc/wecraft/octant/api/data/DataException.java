package cc.wecraft.octant.api.data;

/**
 * 数据层失败。
 *
 * <p>统一包装驱动缺失、SQL 失败、编解码失败等异常，避免下游从
 * {@code SQLException}/{@code IOException} 里猜原因。异常消息应面向
 * 服主：说明是哪个域/仓储/ID 失败，而不是只打印 SQL。</p>
 */
public class DataException extends RuntimeException {

    public DataException(String message) {
        super(message);
    }

    public DataException(String message, Throwable cause) {
        super(message, cause);
    }

    /** 编解码失败的快捷构造，保留原始 payload 的长度而不暴露内容。 */
    public static DataException codecFailure(String name, int payloadLength, Throwable cause) {
        return new DataException("codec failed for " + name + " (payload length "
                + payloadLength + ")", cause);
    }
}
