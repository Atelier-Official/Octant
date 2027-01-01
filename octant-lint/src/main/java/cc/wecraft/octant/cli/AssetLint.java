package cc.wecraft.octant.cli;

import cc.wecraft.octant.api.resourcepack.AssetIssue;
import cc.wecraft.octant.api.resourcepack.AssetItem;
import cc.wecraft.octant.api.resourcepack.AssetLimits;
import cc.wecraft.octant.api.resourcepack.AssetManifest;
import cc.wecraft.octant.api.resourcepack.AssetValidationReport;
import cc.wecraft.octant.api.resourcepack.ResourcePack;
import cc.wecraft.octant.internal.resourcepack.SimpleResourcePackAssetService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 离线校验 {@code resourcepack/manifest.yml} 与同目录资源包文件。
 *
 * <p>清单与派生路径/PNG 画布与透明度/预算/孤儿贴图复用真实
 * {@link SimpleResourcePackAssetService} 口径；额外检查 {@code pack.mcmeta} 基本结构、
 * v1 物品定义 ({@code minecraft:model}) 与 generated 模型 ({@code layer0}) 引用，
 * 避免只有文件存在但内容指向错误。</p>
 */
final class AssetLint {

    private static final String MANIFEST_REL = "resourcepack/manifest.yml";
    private static final String PACK_META_REL = "resourcepack/pack.mcmeta";
    private static final Pattern ITEM_PATH = Pattern.compile("items\\[(\\d+)](?:\\.[A-Za-z0-9_-]+)?");
    private static final Pattern ITEM_UNKNOWN_KEY =
            Pattern.compile("items\\[(\\d+)] has unknown key: ([A-Za-z0-9_-]+)");

    private AssetLint() {
    }

    record Result(int filesScanned, int assetsLoaded, List<LintIssue> issues, Set<String> manifestItems) {
    }

    static Result load(Path root) {
        Path packDir = root.resolve("resourcepack");
        Path manifestFile = packDir.resolve("manifest.yml");
        if (!Files.exists(packDir) && !Files.isRegularFile(manifestFile)) {
            return new Result(0, 0, List.of(), Set.of());
        }
        List<LintIssue> issues = new ArrayList<>();
        int files = Files.isRegularFile(root.resolve("modules").resolve("resourcepack.yml")) ? 1 : 0;
        if (!Files.isRegularFile(manifestFile)) {
            issues.add(LintIssue.error("LINT_MISSING_FIELD", MANIFEST_REL, "", 1,
                    "resourcepack 目录存在但缺少 manifest.yml",
                    "按 docs/42 v1 清单格式新增 resourcepack/manifest.yml，或删除空目录"));
            return new Result(files, 0, List.copyOf(issues), Set.of());
        }
        files++;
        AssetLimits limits = readLimits(root, issues);
        YamlDocument doc = YamlDocument.load(manifestFile, MANIFEST_REL);
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return new Result(files, 0, List.copyOf(issues), Set.of());
        }
        SimpleResourcePackAssetService service = new SimpleResourcePackAssetService(limits);
        AssetManifest manifest;
        try {
            manifest = service.loadManifest(manifestFile);
        } catch (IOException | IllegalArgumentException error) {
            String detail = message(error);
            issues.add(LintIssue.error("ASSET_MANIFEST_INVALID", MANIFEST_REL, manifestErrorPath(detail),
                    manifestErrorLine(doc, detail), "资产清单非法：" + detail,
                    "按 docs/42 v1 清单修正 schema-version/manifest/title/items，且不要出现未知键或重复 ID"));
            return new Result(files, 0, List.copyOf(issues), Set.of());
        }
        List<AssetItem> items = manifest.items();
        Set<String> manifestItems = new LinkedHashSet<>();
        for (AssetItem item : items) {
            manifestItems.add(item.id());
        }
        Map<String, byte[]> packFiles = collectPackFiles(packDir, root, issues);
        if (!packFiles.containsKey("pack.mcmeta")) {
            issues.add(LintIssue.error("PACK_MCMETA_MISSING", PACK_META_REL, "", 1,
                    "资源包缺少 pack.mcmeta", "补充 pack.mcmeta（min_format/max_format 或 pack_format）"));
            packFiles.put("pack.mcmeta", "{\"pack\":{}}".getBytes(StandardCharsets.UTF_8));
        } else {
            checkPackMeta(packFiles.get("pack.mcmeta"), issues);
        }
        checkItemAndModelJson(manifest, packFiles, issues);
        validateWithService(service, manifest, packFiles, issues);
        return new Result(files, items.size(), List.copyOf(issues), Set.copyOf(manifestItems));
    }

    private static String message(Throwable error) {
        String text = error.getMessage();
        if (text == null || text.isBlank()) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            text = cause.getMessage();
            if (text == null || text.isBlank()) {
                return cause.getClass().getSimpleName();
            }
        }
        return text;
    }

    // ---------------------------------------------------------------- limits

    private static AssetLimits readLimits(Path root, List<LintIssue> issues) {
        AssetLimits defaults = AssetLimits.defaults();
        Path config = root.resolve("modules").resolve("resourcepack.yml");
        if (!Files.isRegularFile(config)) {
            return defaults;
        }
        YamlDocument doc = YamlDocument.load(config, "modules/resourcepack.yml");
        if (!doc.valid()) {
            issues.addAll(doc.issues());
            return defaults;
        }
        Object assetsRaw = doc.root().get("assets");
        if (assetsRaw == null) {
            return defaults;
        }
        if (!(assetsRaw instanceof Map<?, ?> assets)) {
            issues.add(LintIssue.error("LINT_TYPE", "modules/resourcepack.yml", "assets",
                    doc.lineOf("assets"), "assets 必须是映射"));
            return defaults;
        }
        long maxTexture = positiveLong(doc, "assets.max-texture-bytes",
                assets.get("max-texture-bytes"), defaults.maxTextureBytes(), issues);
        long maxPack = positiveLong(doc, "assets.max-pack-bytes",
                assets.get("max-pack-bytes"), defaults.maxPackBytes(), issues);
        return new AssetLimits(maxTexture, maxPack);
    }

    private static long positiveLong(YamlDocument doc, String path, Object raw, long fallback,
                                     List<LintIssue> issues) {
        String file = "modules/resourcepack.yml";
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof Number number)) {
            issues.add(LintIssue.error("LINT_TYPE", file, path, doc.lineOf(path),
                    "必须是正整数，实际为 " + ConfigLint.describe(raw)));
            return fallback;
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.rint(value)) {
            issues.add(LintIssue.error("LINT_TYPE", file, path, doc.lineOf(path),
                    "必须是正整数，实际为 " + ConfigLint.describe(raw)));
            return fallback;
        }
        long result = number.longValue();
        if (result <= 0L) {
            issues.add(LintIssue.error("LINT_RANGE", file, path, doc.lineOf(path),
                    "必须大于 0，实际为 " + result));
            return fallback;
        }
        return result;
    }

    // ---------------------------------------------------------------- pack files

    private static Map<String, byte[]> collectPackFiles(Path packDir, Path root, List<LintIssue> issues) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        List<Path> paths;
        try (Stream<Path> walk = Files.walk(packDir)) {
            paths = walk.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException error) {
            issues.add(LintIssue.error("LINT_IO", "resourcepack", "", 0,
                    "无法读取 resourcepack 目录：" + error.getMessage()));
            return files;
        }
        for (Path path : paths) {
            String rel = packDir.relativize(path).toString().replace('\\', '/');
            if (rel.equals("manifest.yml")) {
                continue;
            }
            String rootRel = "resourcepack/" + rel;
            if (!ResourcePack.isAllowedPath(rel)) {
                issues.add(LintIssue.error("ASSET_INVALID_PATH", rootRel, rel, 1,
                        "资源包内路径不受支持：" + rel,
                        "只允许 pack.mcmeta、pack.png、assets/ 与 overlay_*/assets/ 下的文件"));
                continue;
            }
            try {
                files.put(ResourcePack.normalizePath(rel), Files.readAllBytes(path));
            } catch (IOException | IllegalArgumentException error) {
                issues.add(LintIssue.error("LINT_IO", rootRel, rel, 1,
                        "无法读取资源包文件：" + error.getMessage()));
            }
        }
        return files;
    }

    // ---------------------------------------------------------------- pack.mcmeta

    private static void checkPackMeta(byte[] bytes, List<LintIssue> issues) {
        Object parsed;
        try {
            parsed = MiniJson.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException error) {
            issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "", 1,
                    "pack.mcmeta 不是合法 JSON：" + error.getMessage(), "重新生成 pack.mcmeta"));
            return;
        }
        if (!(parsed instanceof Map<?, ?> rootMap)) {
            issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "", 1,
                    "pack.mcmeta 根必须是 JSON 对象", "包含 pack 对象"));
            return;
        }
        Map<String, Object> root = stringMap(rootMap);
        if (!(root.get("pack") instanceof Map<?, ?> packRaw)) {
            issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "pack", 1,
                    "pack.mcmeta 缺少 pack 对象"));
            return;
        }
        Map<String, Object> pack = stringMap(packRaw);
        Object description = pack.get("description");
        if (!validDescription(description)) {
            issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "pack.description", 1,
                    "pack.description 缺失或为空", "补充字符串或文本组件描述"));
        }
        boolean hasMin = pack.containsKey("min_format");
        boolean hasMax = pack.containsKey("max_format");
        if (hasMin || hasMax) {
            int min = formatValue(pack.get("min_format"), true);
            int max = formatValue(pack.get("max_format"), false);
            if (min < 0) {
                issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "pack.min_format", 1,
                        "pack.min_format 缺失或非法（应为非负整数或 [major, minor]）"));
            }
            if (max < 0) {
                issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "pack.max_format", 1,
                        "pack.max_format 缺失或非法（应为非负整数）"));
            }
            if (min >= 0 && max >= 0 && min > max) {
                issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "pack.min_format", 1,
                        "pack.min_format 不能大于 max_format（" + min + " > " + max + "）"));
            }
        } else if (formatValue(pack.get("pack_format"), false) <= 0) {
            issues.add(LintIssue.error("PACK_MCMETA_INVALID", PACK_META_REL, "pack", 1,
                    "pack.mcmeta 缺少有效的格式声明（min_format/max_format 或 pack_format）",
                    "1.21.9+ 推荐 min_format: [75, 0] 与 max_format: 99"));
        }
    }

    private static boolean validDescription(Object value) {
        if (value instanceof String text) {
            return !text.isBlank();
        }
        if (value instanceof List<?> list) {
            return !list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return false;
    }

    private static int formatValue(Object value, boolean allowPair) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (Double.isFinite(d) && d == Math.rint(d) && d >= 0 && d <= Integer.MAX_VALUE) {
                return number.intValue();
            }
            return -1;
        }
        if (allowPair && value instanceof List<?> list && (list.size() == 1 || list.size() == 2)) {
            int first = formatValue(list.get(0), false);
            if (first < 0) {
                return -1;
            }
            if (list.size() == 2) {
                int second = formatValue(list.get(1), false);
                if (second < 0) {
                    return -1;
                }
                // 资源包格式采用 [major, minor]；比较时只看 major 也能保持 min<=max 的语义。
                return first;
            }
            return first;
        }
        return -1;
    }

    // ---------------------------------------------------------------- item/model JSON

    private static void checkItemAndModelJson(AssetManifest manifest, Map<String, byte[]> files,
                                              List<LintIssue> issues) {
        for (AssetItem item : manifest.items()) {
            byte[] definition = files.get(item.itemDefinitionPath());
            if (definition != null) {
                String file = "resourcepack/" + item.itemDefinitionPath();
                try {
                    Object parsed = MiniJson.parse(new String(definition, StandardCharsets.UTF_8));
                    if (!(parsed instanceof Map<?, ?> root)
                            || !(root.get("model") instanceof Map<?, ?> modelRaw)) {
                        throw new IllegalArgumentException("缺少 model 对象");
                    }
                    Map<String, Object> model = stringMap(modelRaw);
                    if (!"minecraft:model".equals(model.get("type"))) {
                        throw new IllegalArgumentException("model.type 必须为 minecraft:model，实际为 "
                                + ConfigLint.describe(model.get("type")));
                    }
                    if (!item.modelId().equals(model.get("model"))) {
                        throw new IllegalArgumentException("model.model 必须为 " + item.modelId()
                                + "，实际为 " + ConfigLint.describe(model.get("model")));
                    }
                } catch (IllegalArgumentException error) {
                    issues.add(LintIssue.error("ASSET_ITEM_DEFINITION_INVALID", file, "model", 1,
                            "物品定义 JSON 非法：" + error.getMessage(),
                            "使用 {model:{type:minecraft:model,model:" + item.modelId() + "}}"));
                }
            }
            byte[] modelBytes = files.get(item.modelPath());
            if (modelBytes != null) {
                String file = "resourcepack/" + item.modelPath();
                try {
                    Object parsed = MiniJson.parse(new String(modelBytes, StandardCharsets.UTF_8));
                    if (!(parsed instanceof Map<?, ?> root)) {
                        throw new IllegalArgumentException("根必须是 JSON 对象");
                    }
                    if (!"minecraft:item/generated".equals(root.get("parent"))) {
                        throw new IllegalArgumentException("parent 必须为 minecraft:item/generated，实际为 "
                                + ConfigLint.describe(root.get("parent")));
                    }
                    if (!(root.get("textures") instanceof Map<?, ?> texturesRaw)) {
                        throw new IllegalArgumentException("缺少 textures 对象");
                    }
                    Map<String, Object> textures = stringMap(texturesRaw);
                    if (!item.textureId().equals(textures.get("layer0"))) {
                        throw new IllegalArgumentException("textures.layer0 必须为 " + item.textureId()
                                + "，实际为 " + ConfigLint.describe(textures.get("layer0")));
                    }
                } catch (IllegalArgumentException error) {
                    issues.add(LintIssue.error("ASSET_MODEL_INVALID", file, "textures.layer0", 1,
                            "模型 JSON 非法：" + error.getMessage(),
                            "使用 generated 模型且 layer0=" + item.textureId()));
                }
            }
        }
    }

    // ---------------------------------------------------------------- service validation

    private static void validateWithService(SimpleResourcePackAssetService service, AssetManifest manifest,
                                            Map<String, byte[]> files, List<LintIssue> issues) {
        ResourcePack pack;
        try {
            pack = new ResourcePack(manifest.id(), 75, manifest.title(), files);
        } catch (RuntimeException error) {
            issues.add(LintIssue.error("ASSET_PACK_INVALID", MANIFEST_REL, "", 1,
                    "无法构造资源包以校验资产：" + message(error)));
            return;
        }
        AssetValidationReport report;
        try {
            report = service.validate(manifest, pack);
        } catch (RuntimeException error) {
            issues.add(LintIssue.error("ASSET_PACK_INVALID", MANIFEST_REL, "", 1,
                    "资产服务校验失败：" + message(error)));
            return;
        }
        for (AssetIssue issue : report.issues()) {
            String path = issue.path();
            String file = path.isEmpty() ? MANIFEST_REL : "resourcepack/" + path;
            LintIssue.Severity severity = issue.error() ? LintIssue.Severity.ERROR : LintIssue.Severity.WARNING;
            issues.add(new LintIssue(severity, issue.code(), file, path, 1, issue.message(),
                    suggestion(issue.code())));
        }
    }

    private static String suggestion(String code) {
        return switch (code) {
            case "MISSING_ITEM_DEFINITION" -> "按资产 ID 生成 assets/<ns>/items/<id>.json（见 docs/42）";
            case "MISSING_MODEL" -> "生成 assets/<ns>/models/item/<id>.json";
            case "MISSING_TEXTURE" -> "补充 assets/<ns>/textures/item/<id>.png";
            case "TEXTURE_TOO_LARGE" -> "压缩贴图或降低画布/色阶，或调整 modules/resourcepack.yml 预算";
            case "TEXTURE_INVALID_PNG" -> "重新导出合法 PNG（IHDR 起始、块完整、包含 IEND）";
            case "TEXTURE_CANVAS_SIZE" -> "使用 16x16、32x32 或 64x64 正方形画布";
            case "TEXTURE_COLOR_TYPE" -> "使用允许的 PNG 色彩类型（2/3/4/6）";
            case "TEXTURE_NO_ALPHA" -> "为贴图加入 alpha 通道或 tRNS 透明";
            case "ORPHAN_TEXTURE" -> "加入 manifest、补模型引用或删除孤儿贴图";
            case "PACK_TOO_LARGE" -> "精简资源包或调整 modules/resourcepack.yml 预算";
            case "PACK_NEAR_BUDGET" -> "提前压缩资产，给后续内容留余量";
            default -> "";
        };
    }

    // ---------------------------------------------------------------- manifest error mapping

    private static String manifestErrorPath(String detail) {
        if (detail == null) {
            return "";
        }
        Matcher itemUnknown = ITEM_UNKNOWN_KEY.matcher(detail);
        if (itemUnknown.find()) {
            return "items[" + itemUnknown.group(1) + "]." + itemUnknown.group(2);
        }
        if (detail.startsWith("manifest has unknown key: ")) {
            return "";
        }
        Matcher item = ITEM_PATH.matcher(detail);
        if (item.find()) {
            return item.group();
        }
        String normalized = detail.startsWith("manifest.") ? detail.substring("manifest.".length()) : detail;
        int colon = normalized.indexOf(':');
        if (colon > 0) {
            normalized = normalized.substring(0, colon);
        }
        int space = normalized.indexOf(' ');
        if (space > 0) {
            normalized = normalized.substring(0, space);
        }
        for (String key : List.of("schema-version", "manifest", "title", "items")) {
            if (normalized.equals(key) || normalized.startsWith(key + " ")) {
                return key;
            }
        }
        return "";
    }

    private static int manifestErrorLine(YamlDocument doc, String detail) {
        String path = manifestErrorPath(detail);
        if (path.isEmpty()) {
            if (detail != null && detail.startsWith("manifest has unknown key: ")) {
                String key = detail.substring("manifest has unknown key: ".length()).trim();
                if (!key.isEmpty()) {
                    return Math.max(1, doc.lineOf(key));
                }
            }
            return 1;
        }
        return Math.max(1, doc.lineOf(path));
    }

    private static Map<String, Object> stringMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }
}
