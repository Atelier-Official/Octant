/**
 * Octant 公开 API 契约。
 *
 * <p>本包是下游插件唯一允许直接编译依赖的包。设计约束：</p>
 * <ul>
 *   <li>不出现 Paper/Bukkit 实现类型，保证 1.21 与 26.x 共用同一份 API；</li>
 *   <li>只暴露模块、能力、服务三类稳定概念，不泄漏内核内部实现；</li>
 *   <li>新增公开类型前先确认它是否真的需要跨版本稳定，避免 API 膨胀。</li>
 * </ul>
 */
package cc.wecraft.octant.api;
