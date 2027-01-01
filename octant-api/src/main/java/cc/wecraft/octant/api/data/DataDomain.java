package cc.wecraft.octant.api.data;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 数据域标识，等于插件命名空间。
 *
 * <p>数据域把不同插件的数据隔离在同一张 SQLite 表中；业务插件不应该
 * 直接拼表名，也不应该用插件显示名当域。构造时只做静态校验，保证值
 * 可以直接参与 SQL 参数与日志输出。</p>
 */
public final class DataDomain {

    /** 允许小写字母、数字、点、下划线和短横线，长度 1–64。 */
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    private final String namespace;

    private DataDomain(String namespace) {
        this.namespace = namespace;
    }

    /**
     * 创建数据域。
     *
     * <p>不做自动小写化：如果允许大小写混用，同一插件可能产生
     * {@code Veyra} 与 {@code veyra} 两个域，迁移和导出会非常难查。</p>
     */
    public static DataDomain of(String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        if (!NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalArgumentException(
                    "invalid data domain: " + namespace + " (expected [a-z0-9][a-z0-9_.-]{0,63})");
        }
        return new DataDomain(namespace);
    }

    public String namespace() {
        return namespace;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DataDomain domain && namespace.equals(domain.namespace);
    }

    @Override
    public int hashCode() {
        return namespace.hashCode();
    }

    @Override
    public String toString() {
        return namespace;
    }
}
