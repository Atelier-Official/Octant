package cc.wecraft.octant.api.datapack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 数据包构造器。
 *
 * <p>负责生成 {@code pack.mcmeta}、函数、函数标签和通用标签；进度、配方与
 * 掉落表提供强类型入口，谓词、物品修饰器等复杂 JSON 仍通过 {@link #raw(String, String)}
 * 写入。这样第一版不会因为强类型覆盖不全而无法落地，同时保留后续替换为
 * 强类型 Builder 的空间。</p>
 */
public final class DataPackBuilder {

    private final String id;
    private String namespace;
    private int packFormat = 48;
    private Integer supportedMin;
    private Integer supportedMax;
    private String description = "";
    private final List<OverlaySpec> overlays = new ArrayList<>();
    private final Map<String, String> files = new LinkedHashMap<>();
    private final Map<String, LinkedHashSet<String>> functionTags = new LinkedHashMap<>();
    private final Map<String, LinkedHashSet<String>> tags = new LinkedHashMap<>();

    private DataPackBuilder(String id) {
        this.id = Objects.requireNonNullElse(id, "").trim();
        this.namespace = this.id;
    }

    public static DataPackBuilder named(String id) {
        return new DataPackBuilder(id);
    }

    public DataPackBuilder namespace(String namespace) {
        this.namespace = Objects.requireNonNullElse(namespace, "").trim();
        return this;
    }

    public DataPackBuilder packFormat(int packFormat) {
        this.packFormat = packFormat;
        return this;
    }

    public DataPackBuilder supportedFormats(int min, int max) {
        if (min < 1 || max < min) {
            throw new IllegalArgumentException("invalid supported formats: " + min + ".." + max);
        }
        this.supportedMin = min;
        this.supportedMax = max;
        return this;
    }

    public DataPackBuilder description(String description) {
        this.description = Objects.requireNonNullElse(description, "");
        return this;
    }

    /**
     * 声明一个 overlay 目录。
     *
     * @param min       最小 pack format
     * @param max       最大 pack format
     * @param directory overlay 目录名，例如 {@code overlay_1_21_11}
     */
    public DataPackBuilder overlay(int min, int max, String directory) {
        if (min < 1 || max < min) {
            throw new IllegalArgumentException("invalid overlay formats: " + min + ".." + max);
        }
        String dir = Objects.requireNonNullElse(directory, "").trim().replace('\\', '/');
        if (dir.isEmpty() || dir.startsWith("/") || dir.contains("..") || dir.contains("/")) {
            throw new IllegalArgumentException("invalid overlay directory: " + directory);
        }
        // Minecraft 的 overlay 内容放在包根的 <directory>/ 下；Octant 的路径白名单
        // 用 overlay_ 前缀识别这种目录，避免把任意根目录当成可执行内容。
        if (!dir.startsWith("overlay_")) {
            throw new IllegalArgumentException("overlay directory must start with overlay_: " + directory);
        }
        overlays.add(new OverlaySpec(min, max, dir));
        return this;
    }

    /**
     * 添加一个函数文件。
     *
     * @param path 相对 {@code data/<namespace>/function} 的路径，例如 {@code init}、
     *             {@code place/main}；不以 {@code .mcfunction} 结尾时自动补上
     */
    public DataPackBuilder function(String path, Consumer<FunctionBuilder> builder) {
        String relative = relative(path);
        if (relative.startsWith("data/")) {
            throw new IllegalArgumentException("function path must be relative to namespace: " + path);
        }
        if (!relative.endsWith(".mcfunction")) {
            relative += ".mcfunction";
        }
        FunctionBuilder fn = new FunctionBuilder();
        Objects.requireNonNull(builder, "builder").accept(fn);
        return raw("data/" + namespace + "/function/" + relative, fn.build());
    }

    /**
     * 添加一个进度（advancement）文件。
     *
     * @param path 相对 {@code data/<namespace>/advancement} 的路径，例如
     *             {@code story/root}；不以 {@code .json} 结尾时自动补上
     */
    public DataPackBuilder advancement(String path, Consumer<AdvancementBuilder> builder) {
        String relative = jsonRelative(path);
        AdvancementBuilder advancement = AdvancementBuilder.builder();
        Objects.requireNonNull(builder, "builder").accept(advancement);
        return raw("data/" + namespace + "/advancement/" + relative, advancement.json());
    }

    /**
     * 添加一个配方文件。
     *
     * @param id     相对 {@code data/<namespace>/recipe} 的路径，例如 {@code food/tea}；
     *               不以 {@code .json} 结尾时自动补上
     * @param recipe 已配置完成的配方 Builder；类型由
     *               {@link RecipeBuilder#shaped()} 等工厂决定
     */
    public DataPackBuilder recipe(String id, RecipeBuilder recipe) {
        String relative = jsonRelative(id);
        Objects.requireNonNull(recipe, "recipe");
        return raw("data/" + namespace + "/recipe/" + relative, recipe.json());
    }

    /**
     * 添加一个掉落表文件。
     *
     * @param path    相对 {@code data/<namespace>/loot_table} 的路径，例如
     *                {@code blocks/tea_crate}；不以 {@code .json} 结尾时自动补上
     * @param builder 掉落表 Builder
     */
    public DataPackBuilder lootTable(String path, Consumer<LootTableBuilder> builder) {
        String relative = jsonRelative(path);
        LootTableBuilder table = LootTableBuilder.builder();
        Objects.requireNonNull(builder, "builder").accept(table);
        return raw("data/" + namespace + "/loot_table/" + relative,
                DataPackJson.write(table.toJson()));
    }

    /**
     * 添加/追加原版函数标签。
     *
     * <p>同一 Builder 内多次调用会合并 values；不同数据包之间的合并由服务端
     * 的 {@code replace:false} 语义处理。</p>
     */
    public DataPackBuilder functionTag(FunctionTag tag, String... functions) {
        Objects.requireNonNull(tag, "tag");
        Objects.requireNonNull(functions, "functions");
        LinkedHashSet<String> values = functionTags.computeIfAbsent(tag.path(), key -> new LinkedHashSet<>());
        for (String function : functions) {
            String value = Objects.requireNonNullElse(function, "").trim();
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        return this;
    }

    /**
     * 添加/追加通用标签。
     *
     * @param path 相对 {@code data/<namespace>/tags} 的路径，例如 {@code item/enchantable}
     */
    public DataPackBuilder tag(String path, Collection<String> values) {
        String relative = relative(path);
        if (relative.startsWith("data/") || relative.startsWith("tags/")) {
            throw new IllegalArgumentException("tag path must be relative to tags: " + path);
        }
        LinkedHashSet<String> target = tags.computeIfAbsent(relative, key -> new LinkedHashSet<>());
        Objects.requireNonNull(values, "values");
        for (String value : values) {
            String text = Objects.requireNonNullElse(value, "").trim();
            if (!text.isEmpty()) {
                target.add(text);
            }
        }
        return this;
    }

    /**
     * 写入任意允许的数据包文件。
     *
     * <p>{@code pack.mcmeta} 由 Builder 统一生成，不能通过 raw 覆盖。复杂 JSON
     * 和 mcfunction 都使用该入口。</p>
     */
    public DataPackBuilder raw(String path, String content) {
        String normalized = DataPack.normalizePath(path);
        if (normalized.equals("pack.mcmeta")) {
            throw new IllegalArgumentException("pack.mcmeta is generated by DataPackBuilder");
        }
        if (files.containsKey(normalized)) {
            throw new IllegalArgumentException("duplicate datapack path: " + normalized);
        }
        files.put(normalized, Objects.requireNonNullElse(content, ""));
        return this;
    }

    public DataPack build() {
        Map<String, String> output = new LinkedHashMap<>(files);
        for (Map.Entry<String, LinkedHashSet<String>> entry : functionTags.entrySet()) {
            String path = "data/minecraft/tags/function/" + entry.getKey() + ".json";
            if (output.containsKey(path)) {
                throw new IllegalStateException("function tag already written by raw: " + path);
            }
            output.put(path, valuesJson(entry.getValue()));
        }
        for (Map.Entry<String, LinkedHashSet<String>> entry : tags.entrySet()) {
            String path = "data/" + namespace + "/tags/" + entry.getKey() + ".json";
            if (output.containsKey(path)) {
                throw new IllegalStateException("tag already written by raw: " + path);
            }
            output.put(path, valuesJson(entry.getValue()));
        }
        output.put("pack.mcmeta", packMeta());
        return new DataPack(id, namespace, packFormat, description, output);
    }

    private String packMeta() {
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"pack\": {\n");
        json.append("    \"pack_format\": ").append(packFormat).append(",\n");
        if (supportedMin != null && supportedMax != null) {
            // 1.21.9 起（pack format 82）改用 min_format/max_format；
            // supported_formats 仍保留给旧版本，但新版会把它当作错误级弃用告警。
            if (packFormat < 82) {
                json.append("    \"supported_formats\": ");
                json.append(formatRange(supportedMin, supportedMax)).append(",\n");
            }
            json.append("    \"min_format\": ").append(supportedMin).append(",\n");
            json.append("    \"max_format\": ").append(supportedMax).append(",\n");
        }
        json.append("    \"description\": [{\"text\": \"").append(jsonEscape(description)).append("\"}]\n");
        json.append("  }");
        if (!overlays.isEmpty()) {
            json.append(",\n  \"overlays\": {\"entries\": [\n");
            for (int index = 0; index < overlays.size(); index++) {
                OverlaySpec overlay = overlays.get(index);
                json.append("    {\"formats\": ").append(formatRange(overlay.min(), overlay.max()))
                        .append(", \"directory\": \"").append(jsonEscape(overlay.directory()))
                        .append("\", \"min_format\": ").append(overlay.min())
                        .append(", \"max_format\": ").append(overlay.max()).append('}');
                if (index + 1 < overlays.size()) {
                    json.append(',');
                }
                json.append('\n');
            }
            json.append("  ]}");
        }
        json.append("\n}\n");
        return json.toString();
    }

    private static String valuesJson(Collection<String> values) {
        StringBuilder json = new StringBuilder("{\"replace\":false,\"values\":[");
        int index = 0;
        for (String value : values) {
            if (index++ > 0) {
                json.append(',');
            }
            json.append('"').append(jsonEscape(value)).append('"');
        }
        return json.append("]}\n").toString();
    }

    private static String formatRange(int min, int max) {
        return min == max ? Integer.toString(min) : "[" + min + ", " + max + "]";
    }

    private static String jsonRelative(String path) {
        String relative = relative(path);
        if (relative.startsWith("data/")) {
            throw new IllegalArgumentException("json path must be relative to namespace: " + path);
        }
        if (!relative.endsWith(".json")) {
            relative += ".json";
        }
        return relative;
    }

    private static String relative(String path) {
        String value = Objects.requireNonNullElse(path, "").trim().replace('\\', '/');
        if (value.isEmpty() || value.startsWith("/") || value.contains("..")) {
            throw new IllegalArgumentException("invalid relative path: " + path);
        }
        return value;
    }

    static String jsonEscape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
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

    private record OverlaySpec(int min, int max, String directory) {
    }
}
