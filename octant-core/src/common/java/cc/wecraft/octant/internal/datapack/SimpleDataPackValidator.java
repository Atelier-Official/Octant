package cc.wecraft.octant.internal.datapack;

import cc.wecraft.octant.api.datapack.DataPack;
import cc.wecraft.octant.api.datapack.DataPackValidator;
import cc.wecraft.octant.api.datapack.ValidationIssue;
import cc.wecraft.octant.api.datapack.ValidationReport;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 数据包默认校验器。
 *
 * <p>校验范围是“能安全安装、能被服务端发现、明显写错会尽早暴露”的基础规则：
 * pack.mcmeta、路径白名单、文件/字节上限、JSON 语法、函数文件、函数标签引用
 * 和 overlay 目录一致性。命令语法、完整 vanilla JSON schema 不在这一版范围内。</p>
 *
 * <p>校验器只读，不修改数据包；发现 IO 错误时转成 ERROR 报告，避免把异常
 * 泄漏到安装流程之外。</p>
 */
public final class SimpleDataPackValidator implements DataPackValidator {

    public static final int DEFAULT_MAX_FILES = 8192;
    public static final long DEFAULT_MAX_BYTES = 16L * 1024L * 1024L;

    private final int maxFiles;
    private final long maxBytes;

    public SimpleDataPackValidator() {
        this(DEFAULT_MAX_FILES, DEFAULT_MAX_BYTES);
    }

    public SimpleDataPackValidator(int maxFiles, long maxBytes) {
        this.maxFiles = Math.max(1, maxFiles);
        this.maxBytes = Math.max(1L, maxBytes);
    }

    @Override
    public ValidationReport validate(DataPack pack) {
        Objects.requireNonNull(pack, "pack");
        Map<String, String> textFiles = new LinkedHashMap<>();
        Set<String> paths = new LinkedHashSet<>();
        long bytes = 0L;
        for (Map.Entry<String, String> entry : pack.files().entrySet()) {
            String path = entry.getKey();
            paths.add(path);
            String content = Objects.requireNonNullElse(entry.getValue(), "");
            bytes += content.getBytes(StandardCharsets.UTF_8).length;
            if (isTextFile(path)) {
                textFiles.put(path, content);
            }
        }
        return validateView(new View(textFiles, paths, paths.size(), bytes,
                pack.namespace(), pack.packFormat()));
    }

    @Override
    public ValidationReport validate(Path packDirectory) {
        if (packDirectory == null || !Files.isDirectory(packDirectory)) {
            return report(List.of(ValidationIssue.error("not_a_directory", "",
                    "datapack directory not found: " + packDirectory)));
        }
        List<ValidationIssue> issues = new ArrayList<>();
        Map<String, String> textFiles = new LinkedHashMap<>();
        Set<String> paths = new LinkedHashSet<>();
        int fileCount = 0;
        long bytes = 0L;
        try (Stream<Path> stream = Files.walk(packDirectory)) {
            List<Path> files = stream.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                String path = packDirectory.relativize(file).toString().replace('\\', '/');
                paths.add(path);
                fileCount++;
                try {
                    bytes += Files.size(file);
                } catch (IOException error) {
                    issues.add(ValidationIssue.error("read_failed", path,
                            "cannot read file size: " + error.getMessage()));
                    continue;
                }
                if (!isTextFile(path)) {
                    continue;
                }
                try {
                    textFiles.put(path, Files.readString(file, StandardCharsets.UTF_8));
                } catch (IOException error) {
                    issues.add(ValidationIssue.error("read_failed", path,
                            "cannot read text file: " + error.getMessage()));
                }
            }
        } catch (IOException | UncheckedIOException error) {
            Throwable cause = error instanceof UncheckedIOException unchecked ? unchecked.getCause() : error;
            issues.add(ValidationIssue.error("walk_failed", "",
                    "cannot walk datapack directory: " + cause.getMessage()));
            return report(issues);
        }
        View view = new View(textFiles, paths, fileCount, bytes, null, 0);
        ValidationReport structural = validateView(view);
        issues.addAll(structural.issues());
        return report(issues);
    }

    private ValidationReport validateView(View view) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (view.fileCount() > maxFiles) {
            issues.add(ValidationIssue.error("too_many_files", "",
                    "datapack has too many files: " + view.fileCount() + " > " + maxFiles));
        }
        if (view.totalBytes() > maxBytes) {
            issues.add(ValidationIssue.error("too_large", "",
                    "datapack is too large: " + view.totalBytes() + " bytes > " + maxBytes));
        }

        for (String path : view.paths()) {
            if (!DataPack.isAllowedPath(path)) {
                issues.add(ValidationIssue.error("path_not_allowed", path,
                        "only pack.mcmeta, pack.png, data/ and overlays/ are allowed"));
            }
        }

        String meta = view.textFiles().get("pack.mcmeta");
        if (meta == null) {
            issues.add(ValidationIssue.error("missing_pack_mcmeta", "pack.mcmeta",
                    "pack.mcmeta is missing or not readable as UTF-8 text"));
            return report(issues);
        }
        JsonObject root = parseObject("pack.mcmeta", meta, issues);
        if (root == null) {
            return report(issues);
        }
        JsonObject pack = object(root, "pack", issues, "pack.mcmeta");
        if (pack == null) {
            return report(issues);
        }
        validatePackMeta(pack, view, issues);
        validateDescription(pack, issues);
        validateOverlays(root, view, issues);
        validateNamespacePaths(view, issues);
        validateTextFiles(view, issues);
        return report(issues);
    }

    private void validatePackMeta(JsonObject pack, View view, List<ValidationIssue> issues) {
        int packFormat = intValue(pack.get("pack_format"), "pack.mcmeta", "pack_format", issues);
        if (packFormat < 0) {
            issues.add(ValidationIssue.error("missing_pack_format", "pack.mcmeta",
                    "pack.pack_format must be a positive integer"));
        } else {
            if (view.expectedPackFormat() > 0 && packFormat != view.expectedPackFormat()) {
                issues.add(ValidationIssue.error("pack_format_mismatch", "pack.mcmeta",
                        "pack.pack_format=" + packFormat
                                + " does not match DataPack.packFormat=" + view.expectedPackFormat()));
            }
        }

        JsonElement supported = pack.get("supported_formats");
        if (supported != null) {
            validateFormatRange(supported, "pack.mcmeta", "supported_formats", issues);
        }
        int minFormat = intValue(pack.get("min_format"), "pack.mcmeta", "min_format", issues);
        int maxFormat = intValue(pack.get("max_format"), "pack.mcmeta", "max_format", issues);
        if ((minFormat >= 0) != (maxFormat >= 0)) {
            issues.add(ValidationIssue.error("incomplete_format_range", "pack.mcmeta",
                    "min_format and max_format must be declared together"));
        }
        if (minFormat >= 0 && maxFormat >= 0 && maxFormat < minFormat) {
            issues.add(ValidationIssue.error("invalid_format_range", "pack.mcmeta",
                    "max_format must be >= min_format"));
        }
    }

    private void validateDescription(JsonObject pack, List<ValidationIssue> issues) {
        JsonElement description = pack.get("description");
        if (description == null || description.isJsonNull()) {
            issues.add(ValidationIssue.warning("missing_description", "pack.mcmeta",
                    "pack.description is absent; clients may show an empty pack name"));
        }
    }

    private void validateOverlays(JsonObject root, View view, List<ValidationIssue> issues) {
        JsonElement overlaysElement = root.get("overlays");
        Set<String> declared = new LinkedHashSet<>();
        if (overlaysElement != null && !overlaysElement.isJsonNull()) {
            JsonObject overlays = object(root, "overlays", issues, "pack.mcmeta");
            if (overlays == null) {
                return;
            }
            JsonElement entriesElement = overlays.get("entries");
            if (entriesElement == null || !entriesElement.isJsonArray()) {
                issues.add(ValidationIssue.error("invalid_overlays", "pack.mcmeta",
                        "overlays.entries must be an array"));
                return;
            }
            JsonArray entries = entriesElement.getAsJsonArray();
            for (int index = 0; index < entries.size(); index++) {
                JsonElement element = entries.get(index);
                if (!element.isJsonObject()) {
                    issues.add(ValidationIssue.error("invalid_overlay_entry", "pack.mcmeta",
                            "overlays.entries[" + index + "] must be an object"));
                    continue;
                }
                JsonObject entry = element.getAsJsonObject();
                String directory = stringValue(entry.get("directory"));
                if (directory == null || directory.isBlank()) {
                    issues.add(ValidationIssue.error("invalid_overlay_directory", "pack.mcmeta",
                            "overlays.entries[" + index + "].directory must not be blank"));
                    continue;
                }
                if (directory.startsWith("/") || directory.contains("..")
                        || directory.contains("\\")) {
                    issues.add(ValidationIssue.error("invalid_overlay_directory", "pack.mcmeta",
                            "overlays.entries[" + index + "].directory is not a safe relative path: "
                                    + directory));
                    continue;
                }
                declared.add(directory);
                JsonElement formats = entry.get("formats");
                if (formats == null) {
                    issues.add(ValidationIssue.error("missing_overlay_formats", "pack.mcmeta",
                            "overlays.entries[" + index + "] is missing formats"));
                } else {
                    validateFormatRange(formats, "pack.mcmeta",
                            "overlays.entries[" + index + "].formats", issues);
                }
                String prefix = directory + "/";
                boolean hasFiles = view.paths().stream().anyMatch(path -> path.startsWith(prefix));
                if (!hasFiles) {
                    String legacyPrefix = "overlays/" + directory + "/";
                    hasFiles = view.paths().stream().anyMatch(path -> path.startsWith(legacyPrefix));
                }
                if (!hasFiles) {
                    issues.add(ValidationIssue.error("empty_overlay", "pack.mcmeta",
                            "overlay directory " + directory + " is declared but has no files"));
                }
            }
        }

        for (String path : view.paths()) {
            String directory = null;
            if (path.startsWith("overlays/")) {
                String relative = path.substring("overlays/".length());
                directory = relative.contains("/")
                        ? relative.substring(0, relative.indexOf('/'))
                        : relative;
            } else if (path.startsWith("overlay_")) {
                directory = path.contains("/") ? path.substring(0, path.indexOf('/')) : path;
            }
            if (directory == null) {
                continue;
            }
            if (!declared.contains(directory)) {
                issues.add(ValidationIssue.warning("undeclared_overlay", path,
                        "overlay directory " + directory + " is not declared in pack.mcmeta"));
            }
        }
    }

    private void validateNamespacePaths(View view, List<ValidationIssue> issues) {
        String expected = view.expectedNamespace();
        if (expected == null || expected.isBlank()) {
            return;
        }
        for (String path : view.paths()) {
            if (!path.startsWith("data/")) {
                continue;
            }
            String[] segments = path.split("/");
            if (segments.length < 2 || segments[1].isBlank()) {
                issues.add(ValidationIssue.error("invalid_data_path", path,
                        "data/ path must contain a namespace folder"));
                continue;
            }
            String namespace = segments[1];
            if (!"minecraft".equals(namespace) && !expected.equals(namespace)) {
                issues.add(ValidationIssue.warning("foreign_namespace", path,
                        "path namespace " + namespace + " differs from declared namespace " + expected));
            }
        }
    }

    private void validateTextFiles(View view, List<ValidationIssue> issues) {
        for (Map.Entry<String, String> entry : view.textFiles().entrySet()) {
            String path = entry.getKey();
            String content = entry.getValue();
            if (path.endsWith(".json") && !path.equals("pack.mcmeta")) {
                JsonElement element = parseJson(path, content, issues);
                if (element == null) {
                    continue;
                }
                if (path.contains("/tags/") || path.startsWith("data/minecraft/tags/")) {
                    validateTagJson(path, element, view, issues);
                }
            } else if (path.endsWith(".mcfunction")) {
                validateFunction(path, content, issues);
            }
        }
    }

    private void validateFunction(String path, String content, List<ValidationIssue> issues) {
        if (content.isBlank()) {
            issues.add(ValidationIssue.warning("empty_function", path,
                    "function file is empty; it will be loaded but does nothing"));
        }
        for (int index = 0; index < content.length(); index++) {
            char ch = content.charAt(index);
            if (Character.isISOControl(ch) && ch != '\n' && ch != '\r' && ch != '\t') {
                issues.add(ValidationIssue.error("control_character", path,
                        "function contains illegal control character U+"
                                + String.format("%04X", (int) ch)));
                break;
            }
        }
        String[] lines = content.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            if (lines[index].length() > 32767) {
                issues.add(ValidationIssue.warning("long_function_line", path,
                        "line " + (index + 1) + " is longer than 32767 characters"));
                break;
            }
        }
    }

    private void validateTagJson(String path, JsonElement element, View view,
                                 List<ValidationIssue> issues) {
        if (!element.isJsonObject()) {
            issues.add(ValidationIssue.error("invalid_tag", path, "tag file must be a JSON object"));
            return;
        }
        JsonObject tag = element.getAsJsonObject();
        JsonElement valuesElement = tag.get("values");
        if (valuesElement == null || !valuesElement.isJsonArray()) {
            issues.add(ValidationIssue.error("invalid_tag_values", path,
                    "tag.values must be an array"));
            return;
        }
        JsonArray values = valuesElement.getAsJsonArray();
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < values.size(); index++) {
            JsonElement valueElement = values.get(index);
            String value = tagValue(valueElement);
            if (value == null || value.isBlank()) {
                issues.add(ValidationIssue.error("invalid_tag_value", path,
                        "tag.values[" + index + "] must be a resource location string or {id:...}"));
                continue;
            }
            if (!seen.add(value)) {
                issues.add(ValidationIssue.warning("duplicate_tag_value", path,
                        "duplicate tag value " + value));
            }
            if (value.startsWith("#")) {
                continue;
            }
            if (!value.contains(":")) {
                // 资源位置允许省略命名空间，默认 minecraft；不要把它误报成错误。
                continue;
            }
            if (path.endsWith("/function/load.json") || path.endsWith("/function/tick.json")) {
                validateFunctionReference(path, value, view, issues);
            }
        }
    }

    private void validateFunctionReference(String tagPath, String value, View view,
                                           List<ValidationIssue> issues) {
        String[] parts = value.split(":", 2);
        if (parts.length != 2) {
            return;
        }
        String namespace = parts[0];
        String function = parts[1];
        if ("minecraft".equals(namespace)) {
            return;
        }
        String functionPath = "data/" + namespace + "/function/" + function + ".mcfunction";
        if (view.paths().contains(functionPath)) {
            return;
        }
        String expected = view.expectedNamespace();
        if (expected != null && expected.equals(namespace)) {
            issues.add(ValidationIssue.error("missing_function", tagPath,
                    "function tag references missing function " + value));
        } else {
            issues.add(ValidationIssue.warning("external_function_reference", tagPath,
                    "cannot verify function from another namespace: " + value));
        }
    }

    private static String tagValue(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return element.getAsString();
        }
        if (element.isJsonObject()) {
            JsonElement id = element.getAsJsonObject().get("id");
            return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()
                    ? id.getAsString() : null;
        }
        return null;
    }

    private static void validateFormatRange(JsonElement element, String path, String field,
                                            List<ValidationIssue> issues) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            int value = element.getAsInt();
            if (value < 1) {
                issues.add(ValidationIssue.error("invalid_format_range", path,
                        field + " must be positive"));
            }
            return;
        }
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.size() != 2) {
                issues.add(ValidationIssue.error("invalid_format_range", path,
                        field + " array must be [min, max]"));
                return;
            }
            int min = intValue(array.get(0), path, field + "[0]", issues);
            int max = intValue(array.get(1), path, field + "[1]", issues);
            if (min >= 0 && max >= 0 && max < min) {
                issues.add(ValidationIssue.error("invalid_format_range", path,
                        field + " max must be >= min"));
            }
            return;
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            int min = intValue(object.get("min_inclusive"), path, field + ".min_inclusive", issues);
            int max = intValue(object.get("max_inclusive"), path, field + ".max_inclusive", issues);
            if (min >= 0 && max >= 0 && max < min) {
                issues.add(ValidationIssue.error("invalid_format_range", path,
                        field + " max_inclusive must be >= min_inclusive"));
            }
            if (min < 0 && max < 0) {
                issues.add(ValidationIssue.error("invalid_format_range", path,
                        field + " object must contain min_inclusive and max_inclusive"));
            }
            return;
        }
        issues.add(ValidationIssue.error("invalid_format_range", path, field
                + " must be an integer, [min, max] array, or range object"));
    }

    private static JsonObject parseObject(String path, String content, List<ValidationIssue> issues) {
        JsonElement element = parseJson(path, content, issues);
        if (element == null) {
            return null;
        }
        if (!element.isJsonObject()) {
            issues.add(ValidationIssue.error("invalid_json", path,
                    "top-level JSON value must be an object"));
            return null;
        }
        return element.getAsJsonObject();
    }

    private static JsonElement parseJson(String path, String content, List<ValidationIssue> issues) {
        try {
            return JsonParser.parseString(Objects.requireNonNullElse(content, ""));
        } catch (RuntimeException error) {
            issues.add(ValidationIssue.error("invalid_json", path,
                    "JSON parse failed: " + error.getMessage()));
            return null;
        }
    }

    private static JsonObject object(JsonObject parent, String field, List<ValidationIssue> issues,
                                      String path) {
        JsonElement element = parent.get(field);
        if (element == null || !element.isJsonObject()) {
            issues.add(ValidationIssue.error("missing_object", path, field + " must be an object"));
            return null;
        }
        return element.getAsJsonObject();
    }

    private static int intValue(JsonElement element, String path, String field,
                                List<ValidationIssue> issues) {
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            return -1;
        }
        try {
            return element.getAsInt();
        } catch (RuntimeException error) {
            issues.add(ValidationIssue.error("invalid_number", path,
                    field + " must be an integer: " + error.getMessage()));
            return -1;
        }
    }

    private static String stringValue(JsonElement element) {
        return element != null && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    private static boolean isTextFile(String path) {
        return path.equals("pack.mcmeta") || path.endsWith(".json") || path.endsWith(".mcfunction");
    }

    private static ValidationReport report(List<ValidationIssue> issues) {
        return new ValidationReport(issues);
    }

    private record View(
            Map<String, String> textFiles,
            Set<String> paths,
            int fileCount,
            long totalBytes,
            String expectedNamespace,
            int expectedPackFormat
    ) {
    }
}
