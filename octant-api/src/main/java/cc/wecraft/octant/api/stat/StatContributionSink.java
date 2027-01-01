package cc.wecraft.octant.api.stat;

/**
 * 属性贡献者提交加成的收集器。
 *
 * <p>一次 {@link StatContributor#contribute(java.util.UUID, StatContributionSink)}
 * 调用对应一个收集器实例。所有 {@link #add} 先暂存，回调正常返回后才由 Octant
 * 一次性写入容器；回调抛异常时本次提交全部丢弃，不会留下半套加成。</p>
 *
 * <p>相同属性、相同计算方式的多条加成由贡献者自行汇总后再提交；收集器不会
 * 自动合并，后写的同身份修饰符会覆盖先写的。</p>
 *
 * @since 1.2.0
 */
public interface StatContributionSink {

    /**
     * 提交一条加成。
     *
     * @param key       属性键，不能为空
     * @param operation 计算方式，不能为空
     * @param value     数值，必须为有限数；百分比 {@code 0.1} 表示 +10%
     */
    void add(StatKey key, StatOperation operation, double value);

    /** 提交固定值加成。 */
    default void flat(StatKey key, double value) {
        add(key, StatOperation.ADD, value);
    }

    /** 提交百分比加成；{@code 0.1} 表示 +10%。 */
    default void percent(StatKey key, double value) {
        add(key, StatOperation.PERCENT, value);
    }
}
