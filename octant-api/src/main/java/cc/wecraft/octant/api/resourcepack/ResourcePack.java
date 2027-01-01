package cc.wecraft.octant.api.resourcepack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 不可变的资源包产物。
 *
 * <p>{@link #files()} 的 key 是相对路径，例如
 * {@code assets/myplugin/items/chair.json}；value 是原始文件字节。构造时校验
 * 路径、资源包 ID 与 {@code pack.mcmeta} 是否存在；真正的 JSON、纹理与客户端
 * 兼容性校验交给下游构建器或外部工具。</p>
 *
 * <p>资源包和世界数据包是两种独立产物：本类型只负责生成可托管的 ZIP，不把
 * 资源包塞进 {@code <world>/datapacks}，也不自动给玩家下发资源包。服务器如何
 * 托管、是否强制、是否合并多个包，由下游插件或服主决定。</p>
 */
public record ResourcePack(
        String id,
        int packFormat,
        String description,
        Map<String, byte[]> files
) {

    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern OVERLAY_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");

    public ResourcePack {
        id = requireText(id, "id");
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid resourcepack id: " + id);
        }
        if (packFormat < 1) {
            throw new IllegalArgumentException("packFormat must be positive");
        }
        description = Objects.requireNonNullElse(description, "");

        Objects.requireNonNull(files, "files");
        Map<String, byte[]> copy = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String path = normalizePath(entry.getKey());
            byte[] content = Objects.requireNonNull(entry.getValue(), "resourcepack content: " + path);
            if (copy.put(path, content) != null) {
                throw new IllegalArgumentException("duplicate resourcepack path: " + path);
            }
        }
        if (!copy.containsKey("pack.mcmeta")) {
            throw new IllegalArgumentException("resourcepack is missing pack.mcmeta");
        }
        files = Collections.unmodifiableMap(copy);
    }

    /**
     * 把资源包文件树写入目录；用于调试、外部打包或与现成资源包合并。
     */
    public void writeTo(Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Files.createDirectories(directory);
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            Path target = directory.resolve(entry.getKey()).normalize();
            if (!target.startsWith(directory.normalize())) {
                throw new IOException("resourcepack path escapes target directory: " + entry.getKey());
            }
            Files.createDirectories(target.getParent());
            Files.write(target, entry.getValue());
        }
    }

    /** 文件路径是否属于允许的资源包根。 */
    public static boolean isAllowedPath(String path) {
        String normalized;
        try {
            normalized = normalizePath(path);
        } catch (RuntimeException ignored) {
            return false;
        }
        return normalized.equals("pack.mcmeta")
                || normalized.equals("pack.png")
                || normalized.startsWith("assets/")
                || isOverlayPath(normalized)
                || isRootMetadata(normalized);
    }

    /**
     * 规范化相对路径，拒绝绝对路径、反斜杠、空段、{@code .} 与 {@code ..}。
     */
    public static String normalizePath(String path) {
        String value = requireText(path, "path").replace('\\', '/');
        if (value.startsWith("/") || value.startsWith("./")) {
            throw new IllegalArgumentException("invalid resourcepack path: " + path);
        }
        for (String segment : value.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("invalid resourcepack path: " + path);
            }
        }
        if (!isRootedPath(value)) {
            throw new IllegalArgumentException("unsupported resourcepack path: " + path);
        }
        return value;
    }

    /** 资源包 ID 是否满足文件名安全要求。 */
    public static boolean isValidId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }

    private static boolean isRootedPath(String value) {
        return value.equals("pack.mcmeta")
                || value.equals("pack.png")
                || value.startsWith("assets/")
                || isOverlayPath(value)
                || isRootMetadata(value);
    }

    private static boolean isOverlayPath(String value) {
        int slash = value.indexOf('/');
        if (slash <= 0 || !value.startsWith("overlay_")) {
            return false;
        }
        String overlay = value.substring(0, slash);
        return OVERLAY_PATTERN.matcher(overlay).matches()
                && value.startsWith(overlay + "/assets/");
    }

    /**
     * 允许资源包根目录的说明/许可文件。
     *
     * <p>Minecraft 会忽略这些文件，但真实分发包经常带 LICENSE/Readme；如果把
     * 它们当成非法路径，会阻止下游直接引用现成资源包。这里只放行根目录下的
     * 纯文本说明文件，不放行子目录或可执行格式。</p>
     */
    private static boolean isRootMetadata(String path) {
        if (path.contains("/")) {
            return false;
        }
        return path.equals("LICENSE")
                || path.equals("LICENSE.txt")
                || path.equals("NOTICE")
                || path.equals("NOTICE.txt")
                || path.endsWith(".md");
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
