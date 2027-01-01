package cc.wecraft.octant.api.datapack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 不可变的数据包产物。
 *
 * <p>{@link #files()} 的 key 是相对路径，例如
 * {@code data/myplugin/function/init.mcfunction}。构造时校验路径、命名空间和
 * 基础文件是否存在；真正的 JSON/命令语法校验交给 {@code DataPackValidator}。</p>
 *
 * <p>overlay 内容按 Minecraft 规则放在包根的 {@code overlay_*}/ 目录，而不是
 * {@code overlays/}；旧式 {@code overlays/} 路径也保留兼容。</p>
 */
public record DataPack(
        String id,
        String namespace,
        int packFormat,
        String description,
        Map<String, String> files
) implements DataPackSource {

    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");

    public DataPack {
        id = requireText(id, "id");
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid datapack id: " + id);
        }
        namespace = requireText(namespace, "namespace");
        if (!NAMESPACE_PATTERN.matcher(namespace).matches()) {
            throw new IllegalArgumentException("invalid datapack namespace: " + namespace);
        }
        if (packFormat < 1) {
            throw new IllegalArgumentException("packFormat must be positive");
        }
        description = Objects.requireNonNullElse(description, "");

        Objects.requireNonNull(files, "files");
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : files.entrySet()) {
            String path = normalizePath(entry.getKey());
            if (copy.put(path, Objects.requireNonNullElse(entry.getValue(), "")) != null) {
                throw new IllegalArgumentException("duplicate datapack path: " + path);
            }
        }
        if (!copy.containsKey("pack.mcmeta")) {
            throw new IllegalArgumentException("datapack is missing pack.mcmeta");
        }
        files = Collections.unmodifiableMap(copy);
    }

    @Override
    public void writeTo(Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Files.createDirectories(directory);
        for (Map.Entry<String, String> entry : files.entrySet()) {
            Path target = directory.resolve(entry.getKey()).normalize();
            if (!target.startsWith(directory.normalize())) {
                throw new IOException("datapack path escapes target directory: " + entry.getKey());
            }
            Files.createDirectories(target.getParent());
            Files.writeString(target, entry.getValue(), StandardCharsets.UTF_8);
        }
    }

    /** 文件路径是否属于允许的数据包根。 */
    public static boolean isAllowedPath(String path) {
        String normalized;
        try {
            normalized = normalizePath(path);
        } catch (RuntimeException ignored) {
            return false;
        }
        return normalized.equals("pack.mcmeta")
                || normalized.equals("pack.png")
                || normalized.startsWith("data/")
                || normalized.startsWith("overlays/")
                || normalized.startsWith("overlay_")
                || isRootMetadata(normalized);
    }

    /**
     * 允许数据包根目录的说明/许可文件。
     *
     * <p>Minecraft 会忽略这些文件，但真实分发包经常带 LICENSE/Readme；如果把
     * 它们当成非法路径，会阻止下游直接引用现成内容包。这里只放行根目录下的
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

    public static String normalizePath(String path) {
        String value = requireText(path, "path").replace('\\', '/');
        if (value.startsWith("/") || value.startsWith("./")) {
            throw new IllegalArgumentException("invalid datapack path: " + path);
        }
        for (String segment : value.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("invalid datapack path: " + path);
            }
        }
        if (!isRootedPath(value)) {
            throw new IllegalArgumentException("unsupported datapack path: " + path);
        }
        return value;
    }

    private static boolean isRootedPath(String value) {
        return value.equals("pack.mcmeta")
                || value.equals("pack.png")
                || value.startsWith("data/")
                || value.startsWith("overlays/")
                || value.startsWith("overlay_")
                || isRootMetadata(value);
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
