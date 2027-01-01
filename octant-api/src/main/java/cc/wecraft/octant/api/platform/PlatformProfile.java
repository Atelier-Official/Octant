package cc.wecraft.octant.api.platform;

import java.util.Set;

/**
 * 当前服务端与 Octant 构件的只读平台画像。
 *
 * <p>下游只应读这个对象做启动指纹、功能降级与日志，不要直接读
 * {@code Bukkit.getVersion()}、{@code getBukkitVersion()} 或反射平台实现。
 * 平台线、Java 版本与 compat 状态的判断都收敛在内核，后续 26.x 小版本
 * 调整不会改变这里的契约。</p>
 *
 * <p>{@link #compatible()} 的语义是“当前 26.x 小版本处于未验证的兼容回退
 * 模式”，不是“服务端可用”。26.1 基线返回 {@code false}；26.2、26.3 及
 * 更高未知小版本返回 {@code true}。1.21 线恒为 {@code false}。Aetheris
 * 等下游应在该值为 {@code true} 时关闭可选的原生属性应用。</p>
 *
 * <p>可选功能请使用 {@link #supports(PlatformCapability)} 或
 * {@link #capabilities()} 判断，不要只凭 {@code PLATFORM_V26} 布尔或
 * {@link #compatible()} 自行推断所有功能是否可用。</p>
 */
public interface PlatformProfile {

    /** 构件所在的版本线：{@code v121}、{@code v26}；无法判定时为 {@code unknown}。 */
    String line();

    /** 服务端主版本，例如 {@code 1.21.11}、{@code 26.3}；不含 {@code -R0.1-SNAPSHOT}。 */
    String serverVersion();

    /** 运行构件所需的 Java 主版本，例如 21、25。 */
    int javaVersion();

    /** 是否处于未验证 26.x 小版本的兼容回退模式。 */
    boolean compatible();

    /** 服务端是否为 Folia。 */
    boolean folia();

    /**
     * 当前平台已发布的全部功能位，结果不可变。
     *
     * <p>默认实现只返回 {@link PlatformCapability#CORE}，供自定义实现渐进
     * 接入；内核实现会按运行时探测返回完整集合。</p>
     */
    default Set<PlatformCapability> capabilities() {
        return Set.of(PlatformCapability.CORE);
    }

    /** 某平台功能位当前是否可用；null 按不可用处理。 */
    default boolean supports(PlatformCapability capability) {
        return capability != null && capabilities().contains(capability);
    }

    /**
     * 全部功能位的稳定一行摘要，例如
     * {@code core=true attribute_apply=true native_dialog=false ...}。
     * 适合启动日志，明确说明哪些可选能力被关闭。
     */
    default String capabilityFingerprint() {
        StringBuilder result = new StringBuilder();
        for (PlatformCapability capability : PlatformCapability.values()) {
            if (result.length() > 0) {
                result.append(' ');
            }
            result.append(capability.id()).append('=').append(supports(capability));
        }
        return result.toString();
    }

    /** 稳定的一行指纹，适合启动日志与问题反馈。 */
    default String fingerprint() {
        return "line=" + line()
                + " server=" + serverVersion()
                + " java=" + javaVersion()
                + " compat=" + compatible()
                + " folia=" + folia();
    }
}
