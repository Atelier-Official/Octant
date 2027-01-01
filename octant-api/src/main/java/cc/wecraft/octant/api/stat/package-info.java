/**
 * 属性键、定义、修饰符与容器契约。
 *
 * <p>本包只依赖 Java 标准库，不携带 Bukkit 类型；业务插件可以安全地把
 * {@link cc.wecraft.octant.api.stat.StatKey} 放进配置、菜单和跨模块消息。
 * 玩家容器由核心的 stat 模块按 UUID 管理，通过 data 模块持久化基础值。</p>
 */
package cc.wecraft.octant.api.stat;
