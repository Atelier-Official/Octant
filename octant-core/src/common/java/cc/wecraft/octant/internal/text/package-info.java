/**
 * text 模块内部实现：解析器、AST、占位符、旧码转换与降级服务。
 *
 * <p>这里不是 API 包，只有 {@code text} 模块和内核入口可以引用。解析器不
 * 依赖 Bukkit，只依赖 Adventure 的值类型，便于在 1.21/26 双线共用并做离线
 * 语法测试。</p>
 */
package cc.wecraft.octant.internal.text;
