/**
 * data 模块内部实现。
 *
 * <p>这个包允许出现 JDBC 与 SQLite 细节；{@code cc.wecraft.octant.api.data}
 * 不得依赖本包，也不得把 Connection 暴露给下游。替换存储实现时，只需要
 * 让 {@link cc.wecraft.octant.api.data.DataService} 的实现继续保持同一契约。</p>
 */
package cc.wecraft.octant.internal.data;
