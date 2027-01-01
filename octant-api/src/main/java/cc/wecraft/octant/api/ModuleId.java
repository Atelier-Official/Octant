package cc.wecraft.octant.api;

import java.util.Objects;

/**
 * 模块标识。
 *
 * <p>模块 ID 同时出现在配置、日志、诊断码和下游插件依赖声明里，因此必须是
 * 稳定、可读、可做文件名/键名的字符串。这里统一限制为小写字母、数字、点、
 * 短横线和下划线，避免出现空格、中文或路径分隔符导致配置定位失败。</p>
 *
 * <p>使用 record 而不是普通类，是为了让 ID 天然具备值语义：两个内容相同的
 * ID 可以直接比较、可以安全地作为 Map 的键。</p>
 */
public record ModuleId(String value) {

    /**
     * 紧凑构造器：在对象创建时完成一次校验。
     *
     * <p>把校验放在这里，任何构造路径（包括反序列化之外的 new）都无法绕过，
     * 比在每个调用点手动检查更可靠。</p>
     */
    public ModuleId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("module id must not be blank");
        }
        if (!value.matches("[a-z0-9._-]+")) {
            throw new IllegalArgumentException("invalid module id: " + value);
        }
    }

    /**
     * 语义化工厂方法，便于在业务代码中写成 {@code ModuleId.of("kernel")}。
     */
    public static ModuleId of(String value) {
        return new ModuleId(value);
    }

    /**
     * 日志与诊断信息中直接输出原始 ID，不暴露 record 的括号结构。
     */
    @Override
    public String toString() {
        return value;
    }
}
