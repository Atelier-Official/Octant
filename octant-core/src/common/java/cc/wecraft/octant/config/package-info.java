/**
 * 配置模块实现，不属于下游公开 API。
 *
 * <p>只加载 Octant 自己的 YAML，并把 {@code ConfigService} 发布到服务表；
 * 下游配置仍放在各自插件目录。</p>
 */
package cc.wecraft.octant.config;
