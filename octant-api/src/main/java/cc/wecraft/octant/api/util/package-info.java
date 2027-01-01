/**
 * 无状态通用工具。
 *
 * <p>本包只放“下游每个插件都会重复写一遍”的小函数：时长解析与格式化、
 * 数值裁剪与紧凑显示、概率/权重抽取、文本形状、位置键、在线玩家查找、实体范围
 * 与血量、方块判断、材质解析、技能范围形状、按形状选目标、方向向量、视线与实体射线、
 * 区块与边界、持久化标记、药水效果与键名缓存、音效与粒子播放。设计边界：</p>
 * <ul>
 *   <li>不注册服务、不持有插件实例、不调度任务，全部方法可直接静态调用；</li>
 *   <li>纯计算类（{@link cc.wecraft.octant.api.util.Times}、
 *       {@link cc.wecraft.octant.api.util.Numbers}、
 *       {@link cc.wecraft.octant.api.util.Rolls}、
 *       {@link cc.wecraft.octant.api.util.Strings}、
 *       {@link cc.wecraft.octant.api.util.Vectors}）不依赖 Bukkit 注册表；</li>
 *   <li>{@link cc.wecraft.octant.api.util.Locations}、
 *       {@link cc.wecraft.octant.api.util.Players}、
 *       {@link cc.wecraft.octant.api.util.Entities}、
 *       {@link cc.wecraft.octant.api.util.Blocks}、
 *       {@link cc.wecraft.octant.api.util.Materials}、
 *       {@link cc.wecraft.octant.api.util.Chunks}、
 *       {@link cc.wecraft.octant.api.util.Shapes}、
 *       {@link cc.wecraft.octant.api.util.Targets}、
 *       {@link cc.wecraft.octant.api.util.Sight}、
 *       {@link cc.wecraft.octant.api.util.Persistent}、
 *       {@link cc.wecraft.octant.api.util.Effects}、
 *       {@link cc.wecraft.octant.api.util.Keys}、
 *       {@link cc.wecraft.octant.api.util.Sounds} 与
 *       {@link cc.wecraft.octant.api.util.Particles} 只使用稳定的 Spigot API，
 *       并要求在主线程调用；</li>
 *   <li>物品堆与背包操作放在 {@code api.item}，因为 {@code ItemStack} 已是
 *       该包的契约边界，不在这里再复制一套。</li>
 * </ul>
 *
 * <p>工具方法不做业务策略：不决定“该不该扣”“该不该触发”，只把边界条件
 * 和格式化口径固定下来。需要事务、幂等或持久化时仍走对应服务。</p>
 */
package cc.wecraft.octant.api.util;
