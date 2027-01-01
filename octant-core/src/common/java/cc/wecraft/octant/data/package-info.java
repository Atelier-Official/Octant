/**
 * data 模块入口。
 *
 * <p>模块类只负责配置、生命周期与能力发布；SQLite、缓存和写队列在
 * {@code cc.wecraft.octant.internal.data} 中实现。这样模块层不直接出现
 * JDBC，诊断层也能按模块状态定位“启用失败”还是“连接失败”。</p>
 */
package cc.wecraft.octant.data;
