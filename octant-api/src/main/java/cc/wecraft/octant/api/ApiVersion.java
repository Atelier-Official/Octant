package cc.wecraft.octant.api;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Octant 公开 API 的语义版本。
 *
 * <p>下游应在启动期比较一次，不满足最低版本时直接拒绝启用并打印原因；
 * 不要把 {@link OctantApi#version()} 的原始字符串做字符串比较。构建号、
 * 快照后缀只用于日志，不参与兼容判断。</p>
 *
 * <p>版本比较只按 major、minor、patch 三段；预发布/快照后缀不改变 API
 * 兼容性，例如 {@code 1.2.0-SNAPSHOT} 与 {@code 1.2.0} 视为同一 API 版本。</p>
 */
public record ApiVersion(int major, int minor, int patch)
        implements Comparable<ApiVersion> {

    private static final Pattern TEXT = Pattern.compile(
            "^\\s*([0-9]+)\\.([0-9]+)\\.([0-9]+)(?:[^0-9].*)?$");

    public ApiVersion {
        if (major < 0 || minor < 0 || patch < 0) {
            throw new IllegalArgumentException(
                    "api version must be non-negative: " + major + "." + minor + "." + patch);
        }
    }

    /** 显式构造，便于下游写最低版本常量。 */
    public static ApiVersion of(int major, int minor, int patch) {
        return new ApiVersion(major, minor, patch);
    }

    /**
     * 解析 {@code major.minor.patch}，允许 {@code -SNAPSHOT}、{@code +build}
     * 等后缀；后缀不参与比较，但必须跟在三段数字之后。
     */
    public static ApiVersion parse(String value) {
        String text = Objects.requireNonNullElse(value, "").trim();
        Matcher matcher = TEXT.matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("invalid api version: " + value);
        }
        return new ApiVersion(
                Integer.parseInt(matcher.group(1)),
                Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3)));
    }

    /** 当前版本是否不低于要求版本。 */
    public boolean isAtLeast(ApiVersion required) {
        return compareTo(Objects.requireNonNull(required, "required")) >= 0;
    }

    @Override
    public int compareTo(ApiVersion other) {
        Objects.requireNonNull(other, "other");
        int result = Integer.compare(major, other.major);
        if (result != 0) {
            return result;
        }
        result = Integer.compare(minor, other.minor);
        if (result != 0) {
            return result;
        }
        return Integer.compare(patch, other.patch);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }
}
