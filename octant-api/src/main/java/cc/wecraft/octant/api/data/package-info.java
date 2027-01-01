/**
 * 数据访问 API。
 *
 * <p>这里刻意不出现 Bukkit/Paper/JDBC 类型：下游只依赖
 * {@link cc.wecraft.octant.api.data.DataService}、仓储与编解码接口，
 * 具体存 SQLite 还是内存由 data 模块决定。这样数据实现替换不会迫使
 * 业务插件重新编译，也不会让业务插件持有数据库连接。</p>
 *
 * <p>值对象和仓储都允许同步读取，但写操作由实现异步落盘；关闭、重载前
 * 必须调用 {@link cc.wecraft.octant.api.data.DataService#flush()}，这是
 * “崩溃后恢复到最近一次 flush”的边界。</p>
 */
package cc.wecraft.octant.api.data;
