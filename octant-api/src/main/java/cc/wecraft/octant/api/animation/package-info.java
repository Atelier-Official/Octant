/**
 * 动画时间线与粒子预设契约（1.3.0 轮 9 落地）。
 *
 * <p>本包只描述服务端时间线：关键帧按 tick 求值、缓动公式确定、播放由
 * {@link cc.wecraft.octant.api.animation.AnimationService} 通过 Octant 调度器
 * 推进；粒子预设只产出原版粒子参数与几何采样口径，不承诺客户端平滑插值，
 * 也不包含镜头、着色器、骨骼动画或资源包动画。所有类型均为纯 JVM 值对象/接口，
 * 不持有 Bukkit 类型，不读取文件。</p>
 */
package cc.wecraft.octant.api.animation;
