package cc.wecraft.octant.api.animation;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 命名粒子预设库服务（随 animation 模块注册与注销）。
 *
 * <p>仓库内提供一组开箱即用的 {@code octant:*} 预设，并允许通过
 * {@code modules/animation.yml} 的 {@code presets} 段增加或覆盖预设。
 * 预设只描述原版粒子的几何采样与参数范围；实际 {@code World.spawnParticle}
 * 由调用方执行。</p>
 */
public interface ParticlePresetService {

    /** 全部预设 ID（字典序、不可变）。 */
    Set<String> ids();

    /**
     * 按 ID 查找预设；未写命名空间时按 {@code octant:} 归一化。
     * ID 为空、格式非法或不存在均返回空。
     */
    Optional<ParticlePreset> find(String id);

    /** 使用全部默认参数解析预设。 */
    default ResolvedParticlePreset resolve(String id) {
        return resolve(id, Map.of());
    }

    /**
     * 按 schema 校验并解析覆盖参数。
     *
     * @param id        预设 ID（可省略 {@code octant:} 前缀）
     * @param overrides 参数覆盖；未知参数/类型错误/越界/粒子数超过限额均拒绝
     * @throws AnimationException {@code PRESET_UNKNOWN}、{@code PRESET_PARAMETER_UNKNOWN}、
     *                            {@code PRESET_PARAMETER_INVALID} 或 {@code PRESET_LIMIT}
     */
    ResolvedParticlePreset resolve(String id, Map<String, ?> overrides);
}
