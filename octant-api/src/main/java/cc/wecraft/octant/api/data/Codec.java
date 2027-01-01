package cc.wecraft.octant.api.data;

/**
 * 值对象与持久化文本之间的编解码器。
 *
 * <p>P1 先用字符串作为持久化边界，具体用 JSON、CSV 还是自定义格式由
 * 业务插件决定；核心不引入 JSON 库，避免把序列化选择绑死。实现必须
 * 保证 {@code decode(encode(value))} 对业务关心的字段可逆。</p>
 *
 * <p>编解码在调用线程执行，失败应抛 {@link DataException}；仓储会把
 * 异常连同域名、仓储名一起记录，而不是吞掉后返回空值。</p>
 */
public interface Codec<T> {

    /** 把值对象编码为可写入 TEXT 列的字符串；不允许返回 null。 */
    String encode(T value);

    /** 把持久化字符串还原为值对象；payload 非 null。 */
    T decode(String payload);
}
