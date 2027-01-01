package cc.wecraft.octant.api.data;

/**
 * 某个数据域的仓储工厂。
 *
 * <p>域一旦确定，仓储名只在域内唯一；同名的仓储重复创建必须返回同一个
 * 实例，否则两个缓存会各自写入同一行，最后写入者覆盖前者。仓储名同样
 * 只允许小写字母、数字、点、下划线和短横线。</p>
 *
 * <p><strong>线程模型：非线程安全，只允许主服务器线程调用。</strong>
 * {@code repository()} / {@code players()} 会创建或访问仓储缓存，禁止从异步
 * 线程调用；{@code flush()} 是耐久屏障，允许任意线程调用（写线程内自等待保护）。</p>
 */
public interface DataStore {

    /** 当前域。 */
    DataDomain domain();

    /**
     * 获取或创建仓储。仅主服务器线程调用。
     *
     * @param name  域内唯一仓储名，例如 {@code records}、{@code player}
     * @param type  值类型，用于诊断和重复注册检查
     * @param codec 序列化实现；同一仓储重复创建时不得更换 codec
     */
    <T, ID> Repository<T, ID> repository(String name, Class<T> type, Codec<T> codec);

    /**
     * 玩家数据便捷仓储，固定使用仓储名 {@code player}，ID 为 UUID 字符串。
     * 仅主服务器线程调用；返回的 {@code PlayerDataStore} 同样只允许主线程使用。
     */
    <T> PlayerDataStore<T> players(Class<T> type, Codec<T> codec);

    /**
     * 等待本数据域已提交的写操作落盘，并把本域写失败抛给调用方。
     *
     * <p>这是比 {@link DataService#flush()} 更窄的耐久屏障：只等待本域在调用前
     * 已入队的写，不会因为其他插件的写队列积压而一起阻塞。调用后新提交的写
     * 不保证包含在本次屏障内。未发生写操作时立即返回。</p>
     *
     * <p>可在任意线程调用（包括异步线程）；不要在 data 写线程内部调用，
     * 实现会检测并避免自等待。</p>
     */
    void flush();
}
