/**
 * 声明式技能 API。
 *
 * <p>设计边界：</p>
 * <ul>
 *   <li>不暴露 Bukkit/Paper 类型，实体一律用 UUID 表示；</li>
 *   <li>编译结果不可变，执行器可在主线程和调度器续接之间安全传递；</li>
 *   <li>失败分类稳定，命令层据此给出冷却、能量、权限等提示；</li>
 *   <li>阶段参数保留为 Map，允许下游读取扩展字段而不改动 API。</li>
 * </ul>
 */
package cc.wecraft.octant.api.action;
