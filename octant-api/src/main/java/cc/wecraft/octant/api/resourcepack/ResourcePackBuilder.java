package cc.wecraft.octant.api.resourcepack;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 资源包构建器。
 *
 * <p>默认面向 1.21.11 与 26.x 两条线：使用 1.21.9+ 的
 * {@code min_format=[75,0]}、{@code max_format=99}，因此 1.21.11 的 75 与 26.3
 * 的 97 都会被客户端接受。下游可以显式覆盖格式范围，但必须自行确认目标版本。</p>
 *
 * <p>常用入口：{@link #itemModel(String, String, String)} 生成 1.21.4+ 的
 * {@code assets/<ns>/items/<id>.json} 物品定义；
 * {@link #itemGeneratedModel(String, String, String)} 生成继承
 * {@code minecraft:item/generated} 的模型；{@link #texture(String, String, byte[])}
 * 写入 PNG。需要更复杂的模型、动画、字体或语言文件时用 {@link #file(String, byte[])}
 * 直接追加。</p>
 */
public final class ResourcePackBuilder {

    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern ASSET_PATTERN = Pattern.compile("[a-z0-9_./-]{1,256}");
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private final String id;
    private int packFormat = 75;
    private int supportedMin = 75;
    private int supportedMax = 99;
    private String description = "";
    private byte[] icon;
    private final Map<String, byte[]> files = new LinkedHashMap<>();

    private ResourcePackBuilder(String id) {
        this.id = id;
    }

    public static ResourcePackBuilder named(String id) {
        return new ResourcePackBuilder(id);
    }

    public ResourcePackBuilder packFormat(int packFormat) {
        if (packFormat < 1) {
            throw new IllegalArgumentException("packFormat must be positive");
        }
        this.packFormat = packFormat;
        return this;
    }

    public ResourcePackBuilder supportedFormats(int min, int max) {
        if (min < 1 || max < min) {
            throw new IllegalArgumentException("invalid supported formats: " + min + ".." + max);
        }
        this.supportedMin = min;
        this.supportedMax = max;
        return this;
    }

    public ResourcePackBuilder description(String description) {
        this.description = Objects.requireNonNullElse(description, "");
        return this;
    }

    /** 设置 {@code pack.png}；只接受 PNG 签名正确的字节。 */
    public ResourcePackBuilder icon(byte[] png) {
        requirePng(png, "pack icon");
        this.icon = png.clone();
        return this;
    }

    /**
     * 追加任意文件。路径必须位于 {@code assets/}、{@code overlay_*&#47;assets/}、
     * {@code pack.mcmeta}、{@code pack.png} 或根目录说明文件。
     *
     * <p>{@code pack.mcmeta} 与 {@code pack.png} 由构建器管理；需要图标请用
     * {@link #icon(byte[])}，不要直接写同名文件。</p>
     */
    public ResourcePackBuilder file(String path, byte[] content) {
        String normalized = ResourcePack.normalizePath(path);
        if (normalized.equals("pack.mcmeta") || normalized.equals("pack.png")) {
            throw new IllegalArgumentException("builder owns " + normalized + "; use packFormat/icon instead");
        }
        Objects.requireNonNull(content, "content");
        if (files.put(normalized, content.clone()) != null) {
            throw new IllegalArgumentException("duplicate resourcepack path: " + normalized);
        }
        return this;
    }

    public ResourcePackBuilder text(String path, String content) {
        Objects.requireNonNull(content, "content");
        return file(path, content.getBytes(StandardCharsets.UTF_8));
    }

    /** 追加 JSON 文件；不在这里做 schema 校验。 */
    public ResourcePackBuilder json(String path, String json) {
        Objects.requireNonNull(json, "json");
        return text(path, json);
    }

    /**
     * 生成 1.21.4+ 的物品定义：{@code assets/<namespace>/items/<itemPath>.json}。
     *
     * <p>{@code modelId} 是完整资源位置，例如 {@code myplugin:item/chair}。</p>
     */
    public ResourcePackBuilder itemModel(String namespace, String itemPath, String modelId) {
        String path = assetPath(namespace, "items", stripExtension(itemPath, ".json") + ".json");
        String model = requireLocation(modelId, "model");
        String json = "{\n"
                + "  \"model\": {\n"
                + "    \"type\": \"minecraft:model\",\n"
                + "    \"model\": \"" + jsonEscape(model) + "\"\n"
                + "  }\n"
                + "}\n";
        return file(path, json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 生成继承 {@code minecraft:item/generated} 的简单平面模型：
     * {@code assets/<namespace>/models/<modelPath>.json}。
     */
    public ResourcePackBuilder itemGeneratedModel(String namespace, String modelPath, String textureId) {
        String path = assetPath(namespace, "models", stripExtension(modelPath, ".json") + ".json");
        String texture = requireLocation(textureId, "texture");
        String json = "{\n"
                + "  \"parent\": \"minecraft:item/generated\",\n"
                + "  \"textures\": {\n"
                + "    \"layer0\": \"" + jsonEscape(texture) + "\"\n"
                + "  }\n"
                + "}\n";
        return file(path, json.getBytes(StandardCharsets.UTF_8));
    }

    /** 写入 PNG 纹理：{@code assets/<namespace>/textures/<texturePath>.png}。 */
    public ResourcePackBuilder texture(String namespace, String texturePath, byte[] png) {
        requirePng(png, "texture " + texturePath);
        String path = assetPath(namespace, "textures", stripExtension(texturePath, ".png") + ".png");
        return file(path, png);
    }

    public ResourcePack build() {
        Objects.requireNonNull(id, "id");
        Map<String, byte[]> output = new LinkedHashMap<>(files);
        output.put("pack.mcmeta", packMeta().getBytes(StandardCharsets.UTF_8));
        if (icon != null) {
            output.put("pack.png", icon.clone());
        }
        return new ResourcePack(id, packFormat, description, output);
    }

    private String packMeta() {
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"pack\": {\n");
        // 1.21.9（资源包格式 65）起改用 min_format/max_format；只有范围回退到
        // 65 以前时才同时保留 pack_format + supported_formats。当前默认范围
        // 75..99，覆盖 1.21.11（75）与 26.3（97.1）。
        boolean legacy = supportedMin < 65;
        if (legacy) {
            json.append("    \"pack_format\": ").append(packFormat).append(",\n");
            json.append("    \"supported_formats\": [").append(supportedMin)
                    .append(", ").append(supportedMax).append("],\n");
        }
        json.append("    \"min_format\": [").append(supportedMin).append(", 0],\n");
        json.append("    \"max_format\": ").append(supportedMax).append(",\n");
        json.append("    \"description\": [{\"text\": \"").append(jsonEscape(description)).append("\"}]\n");
        json.append("  }\n");
        json.append("}\n");
        return json.toString();
    }

    private static String assetPath(String namespace, String directory, String path) {
        String ns = requireNamespace(namespace);
        String relative = Objects.requireNonNullElse(path, "").replace('\\', '/');
        if (relative.startsWith("/") || relative.contains("..")
                || !ASSET_PATTERN.matcher(relative).matches()) {
            throw new IllegalArgumentException("invalid asset path: " + path);
        }
        String full = "assets/" + ns + "/" + directory + "/" + relative;
        ResourcePack.normalizePath(full);
        return full;
    }

    private static String requireNamespace(String namespace) {
        String value = Objects.requireNonNullElse(namespace, "").trim();
        if (!NAMESPACE_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid resourcepack namespace: " + namespace);
        }
        return value;
    }

    private static String requireLocation(String location, String field) {
        String value = Objects.requireNonNullElse(location, "").trim();
        int separator = value.indexOf(':');
        if (separator <= 0 || separator == value.length() - 1) {
            throw new IllegalArgumentException(field + " must be namespace:path: " + location);
        }
        String namespace = value.substring(0, separator);
        String path = value.substring(separator + 1);
        if (!NAMESPACE_PATTERN.matcher(namespace).matches() || !ASSET_PATTERN.matcher(path).matches()) {
            throw new IllegalArgumentException("invalid " + field + ": " + location);
        }
        return value;
    }

    private static String stripExtension(String path, String extension) {
        String value = Objects.requireNonNullElse(path, "").trim();
        if (value.toLowerCase(java.util.Locale.ROOT).endsWith(extension)) {
            return value.substring(0, value.length() - extension.length());
        }
        return value;
    }

    private static void requirePng(byte[] png, String field) {
        Objects.requireNonNull(png, field);
        if (png.length < PNG_SIGNATURE.length) {
            throw new IllegalArgumentException(field + " must be a PNG file");
        }
        for (int index = 0; index < PNG_SIGNATURE.length; index++) {
            if (png[index] != PNG_SIGNATURE[index]) {
                throw new IllegalArgumentException(field + " must be a PNG file");
            }
        }
    }

    private static String jsonEscape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }
}
