package cc.wecraft.octant.api.resourcepack;

import java.util.Objects;

/**
 * 一条资产校验问题。
 *
 * @param code     稳定的问题码（例如 {@code TEXTURE_NO_ALPHA}），供测试与门禁匹配
 * @param severity 严重级别
 * @param path     相关资源包内路径；包级问题（如 {@code PACK_TOO_LARGE}）为空串
 * @param message  人类可读说明
 */
public record AssetIssue(String code, AssetIssueSeverity severity, String path, String message) {

    public AssetIssue {
        code = requireText(code, "code");
        severity = Objects.requireNonNull(severity, "severity");
        path = Objects.requireNonNullElse(path, "");
        message = Objects.requireNonNullElse(message, "");
    }

    public boolean error() {
        return severity == AssetIssueSeverity.ERROR;
    }

    /** 单行文本表示，例如 {@code ERROR TEXTURE_NO_ALPHA [assets/...png]: ...}。 */
    public String format() {
        String location = path.isEmpty() ? "" : " [" + path + "]";
        return severity + " " + code + location + ": " + message;
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
