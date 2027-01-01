package cc.wecraft.octant.internal.resourcepack;

import cc.wecraft.octant.api.resourcepack.AssetIssue;
import cc.wecraft.octant.api.resourcepack.AssetIssueSeverity;
import cc.wecraft.octant.api.resourcepack.AssetItem;
import cc.wecraft.octant.api.resourcepack.AssetLimits;
import cc.wecraft.octant.api.resourcepack.AssetManifest;
import cc.wecraft.octant.api.resourcepack.AssetRarity;
import cc.wecraft.octant.api.resourcepack.AssetValidationReport;
import cc.wecraft.octant.api.resourcepack.ResourcePack;
import cc.wecraft.octant.api.resourcepack.ResourcePackAssetService;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1 资产清单、校验与 HTML contact sheet 的默认实现。
 *
 * <p>实现保持纯 JVM：不依赖 Bukkit、AWT 或客户端，只读取 {@link ResourcePack#files()}
 * 的字节与清单记录；PNG 只解析签名、IHDR 与块边界（tRNS/IEND），不重新编码或
 * 修改贴图。HTML 接触表把贴图以 base64 内联，文件可离线单独打开。</p>
 */
public final class SimpleResourcePackAssetService implements ResourcePackAssetService {

    private static final Pattern MANIFEST_ID = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern LOCATION = Pattern.compile("\"([a-z0-9_.-]{1,64}):([a-z0-9_./-]{1,200})\"");
    private static final Set<String> MANIFEST_KEYS = Set.of("schema-version", "manifest", "title", "items");
    private static final Set<String> ITEM_KEYS = Set.of("id", "display-name", "rarity");
    private static final Set<Integer> ALLOWED_SIZES = Set.of(16, 32, 64);
    private static final Set<Integer> ALLOWED_COLOR_TYPES = Set.of(2, 3, 4, 6);
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private final AssetLimits limits;

    public SimpleResourcePackAssetService() {
        this(AssetLimits.defaults());
    }

    public SimpleResourcePackAssetService(AssetLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    @Override
    public AssetLimits limits() {
        return limits;
    }

    @Override
    public AssetManifest loadManifest(Path yaml) throws IOException {
        Objects.requireNonNull(yaml, "yaml");
        if (!Files.isRegularFile(yaml)) {
            throw new IOException("asset manifest not found: " + yaml);
        }
        String text = Files.readString(yaml, StandardCharsets.UTF_8);
        Object root;
        try {
            root = new Yaml().load(text);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("invalid asset manifest YAML: "
                    + Objects.requireNonNullElse(error.getMessage(), error.getClass().getSimpleName()), error);
        }
        return parseManifest(root);
    }

    @Override
    public AssetValidationReport validate(AssetManifest manifest, ResourcePack pack) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(pack, "pack");
        Map<String, byte[]> files = pack.files();
        List<AssetIssue> issues = new ArrayList<>();
        Set<String> manifestTextures = new LinkedHashSet<>();
        int textures = 0;

        for (AssetItem item : manifest.items()) {
            if (!files.containsKey(item.itemDefinitionPath())) {
                issues.add(issue("MISSING_ITEM_DEFINITION", AssetIssueSeverity.ERROR,
                        item.itemDefinitionPath(), "manifest item " + item.id() + " has no item definition"));
            }
            if (!files.containsKey(item.modelPath())) {
                issues.add(issue("MISSING_MODEL", AssetIssueSeverity.ERROR,
                        item.modelPath(), "manifest item " + item.id() + " has no model"));
            }
            String texturePath = item.texturePath();
            manifestTextures.add(texturePath);
            byte[] texture = files.get(texturePath);
            if (texture == null) {
                issues.add(issue("MISSING_TEXTURE", AssetIssueSeverity.ERROR,
                        texturePath, "manifest item " + item.id() + " has no texture"));
            } else {
                textures++;
                inspectTexture(texturePath, texture, issues);
            }
        }

        Set<String> referencedTextures = new HashSet<>(manifestTextures);
        collectJsonTextureReferences(files, referencedTextures);
        List<String> orderedPaths = new ArrayList<>(files.keySet());
        orderedPaths.sort(String::compareTo);
        for (String path : orderedPaths) {
            if (isTexturePng(path) && !referencedTextures.contains(path)) {
                issues.add(issue("ORPHAN_TEXTURE", AssetIssueSeverity.WARNING, path,
                        "texture is not referenced by the manifest or any model/item JSON"));
            }
        }

        long packBytes = 0L;
        for (byte[] content : files.values()) {
            packBytes += content.length;
        }
        if (packBytes > limits.maxPackBytes()) {
            issues.add(issue("PACK_TOO_LARGE", AssetIssueSeverity.ERROR, "",
                    "resource pack is " + packBytes + " bytes, budget is " + limits.maxPackBytes() + " bytes"));
        } else if (packBytes * 100L >= limits.maxPackBytes() * 80L) {
            issues.add(issue("PACK_NEAR_BUDGET", AssetIssueSeverity.WARNING, "",
                    "resource pack is " + packBytes + " bytes ("
                            + percent(packBytes, limits.maxPackBytes()) + " of "
                            + limits.maxPackBytes() + " byte budget)"));
        }
        return new AssetValidationReport(issues, manifest.items().size(), textures, packBytes,
                limits.maxPackBytes());
    }

    @Override
    public Path writeContactSheet(AssetManifest manifest, ResourcePack pack,
                                  AssetValidationReport report, Path outputHtml) throws IOException {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(pack, "pack");
        Objects.requireNonNull(report, "report");
        Objects.requireNonNull(outputHtml, "outputHtml");
        Path target = outputHtml.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.writeString(temp, renderContactSheet(manifest, pack, report), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return target;
    }

    private void inspectTexture(String path, byte[] bytes, List<AssetIssue> issues) {
        if (bytes.length > limits.maxTextureBytes()) {
            issues.add(issue("TEXTURE_TOO_LARGE", AssetIssueSeverity.ERROR, path,
                    "texture is " + bytes.length + " bytes, limit is " + limits.maxTextureBytes() + " bytes"));
        }
        PngInfo info = PngInfo.parse(bytes);
        if (!info.valid()) {
            issues.add(issue("TEXTURE_INVALID_PNG", AssetIssueSeverity.ERROR, path, info.reason()));
            return;
        }
        if (info.width() != info.height() || !ALLOWED_SIZES.contains(info.width())) {
            issues.add(issue("TEXTURE_CANVAS_SIZE", AssetIssueSeverity.ERROR, path,
                    "texture is " + info.width() + "x" + info.height()
                            + "; allowed square sizes are 16x16, 32x32, 64x64"));
        }
        if (!ALLOWED_COLOR_TYPES.contains(info.colorType())) {
            issues.add(issue("TEXTURE_COLOR_TYPE", AssetIssueSeverity.ERROR, path,
                    "PNG color type " + info.colorType()
                            + " is not allowed; use 2 (RGB), 3 (indexed), 4 (gray+alpha) or 6 (RGBA)"));
        } else if (!info.hasAlpha()) {
            issues.add(issue("TEXTURE_NO_ALPHA", AssetIssueSeverity.ERROR, path,
                    "texture has no alpha channel or tRNS transparency (color type " + info.colorType() + ")"));
        }
    }

    private static void collectJsonTextureReferences(Map<String, byte[]> files, Set<String> referenced) {
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            if (!entry.getKey().endsWith(".json") || !entry.getKey().startsWith("assets/")) {
                continue;
            }
            String text = new String(entry.getValue(), StandardCharsets.UTF_8);
            Matcher matcher = LOCATION.matcher(text);
            while (matcher.find()) {
                String namespace = matcher.group(1);
                String path = matcher.group(2);
                String candidate = path.startsWith("textures/")
                        ? "assets/" + namespace + "/" + path + ".png"
                        : "assets/" + namespace + "/textures/" + path + ".png";
                if (files.containsKey(candidate)) {
                    referenced.add(candidate);
                }
            }
        }
    }

    private static boolean isTexturePng(String path) {
        if (!path.startsWith("assets/") || !path.endsWith(".png") || path.contains("..")) {
            return false;
        }
        String rest = path.substring("assets/".length());
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String namespace = rest.substring(0, slash);
        String tail = rest.substring(slash + 1);
        return MANIFEST_ID.matcher(namespace).matches() && tail.startsWith("textures/")
                && tail.length() > "textures/".length();
    }

    private static AssetManifest parseManifest(Object root) {
        Map<String, Object> map = requireMap(root, "manifest");
        rejectUnknownKeys(map, MANIFEST_KEYS, "manifest");
        Object rawVersion = map.get("schema-version");
        if (!(rawVersion instanceof Number number)
                || number.longValue() != 1L || number.doubleValue() != 1.0d) {
            throw new IllegalArgumentException("manifest.schema-version must be 1");
        }
        String id = requireText(map.get("manifest"), "manifest.manifest");
        if (!MANIFEST_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("manifest.manifest has invalid id: " + id);
        }
        String title = requireText(map.get("title"), "manifest.title");
        if (title.length() > 128) {
            throw new IllegalArgumentException("manifest.title is longer than 128 characters");
        }
        Object rawItems = map.get("items");
        if (!(rawItems instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("manifest.items must be a non-empty list");
        }
        List<AssetItem> items = new ArrayList<>(list.size());
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < list.size(); index++) {
            String path = "manifest.items[" + index + "]";
            Map<String, Object> itemMap = requireMap(list.get(index), path);
            rejectUnknownKeys(itemMap, ITEM_KEYS, path);
            String itemId = requireText(itemMap.get("id"), path + ".id");
            String displayName = requireText(itemMap.get("display-name"), path + ".display-name");
            String rarityText = requireText(itemMap.get("rarity"), path + ".rarity");
            AssetRarity rarity;
            try {
                rarity = AssetRarity.parse(rarityText);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(path + ".rarity: " + error.getMessage(), error);
            }
            AssetItem item;
            try {
                item = new AssetItem(itemId, displayName, rarity);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException(path + ": " + error.getMessage(), error);
            }
            if (!seen.add(item.id())) {
                throw new IllegalArgumentException("duplicate asset id: " + item.id());
            }
            items.add(item);
        }
        return new AssetManifest(id, title, items);
    }

    private static Map<String, Object> requireMap(Object value, String field) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException(field + " must be a mapping");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException(field + " has a non-string key: " + entry.getKey());
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    private static void rejectUnknownKeys(Map<String, Object> map, Set<String> allowed, String field) {
        for (String key : map.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException(field + " has unknown key: " + key);
            }
        }
    }

    private static String requireText(Object value, String field) {
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return trimmed;
    }

    private static AssetIssue issue(String code, AssetIssueSeverity severity, String path, String message) {
        return new AssetIssue(code, severity, path, message);
    }

    private static String percent(long value, long budget) {
        if (budget <= 0L) {
            return "0.0%";
        }
        return String.format(Locale.ROOT, "%.1f%%", value * 100.0d / budget);
    }

    private String renderContactSheet(AssetManifest manifest, ResourcePack pack,
                                      AssetValidationReport report) {
        Map<String, byte[]> files = pack.files();
        StringBuilder html = new StringBuilder(16384);
        html.append("<!doctype html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"utf-8\">\n");
        html.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
        html.append("<title>").append(escapeHtml(manifest.title())).append(" · 资产接触表</title>\n");
        html.append(CONTACT_SHEET_CSS);
        html.append("</head>\n<body>\n<main class=\"sheet\">\n");
        html.append("<header class=\"hero\">\n");
        html.append("<div class=\"eyebrow\">OCTANT ASSET CONTACT SHEET · SPEC V1</div>\n");
        html.append("<h1>").append(escapeHtml(manifest.title())).append("</h1>\n");
        html.append("<p class=\"meta\">manifest <code>").append(escapeHtml(manifest.id()))
                .append("</code> · pack <code>").append(escapeHtml(pack.id()))
                .append("</code> · items ").append(report.items())
                .append(" · textures ").append(report.textures())
                .append(" · errors ").append(report.errorCount())
                .append(" · warnings ").append(report.warningCount())
                .append(" · pack ").append(report.packBytes()).append(" B / ")
                .append(report.budgetBytes()).append(" B (")
                .append(percent(report.packBytes(), report.budgetBytes())).append(")</p>\n");
        html.append("<div class=\"status ").append(report.valid() ? "valid" : "invalid").append("\">")
                .append(report.valid() ? "校验通过 VALID" : "需修正 INVALID").append("</div>\n");
        html.append("</header>\n");

        html.append("<section class=\"issues\">\n<h2>校验问题</h2>\n");
        if (report.issues().isEmpty()) {
            html.append("<p class=\"empty\">无校验问题</p>\n");
        } else {
            html.append("<ul>\n");
            for (AssetIssue issue : report.issues()) {
                html.append("<li class=\"").append(issue.error() ? "error" : "warning").append("\">");
                html.append("<code>").append(escapeHtml(issue.code())).append("</code>");
                if (!issue.path().isEmpty()) {
                    html.append(" <span class=\"path\">").append(escapeHtml(issue.path())).append("</span>");
                }
                html.append(" <span class=\"message\">").append(escapeHtml(issue.message())).append("</span></li>\n");
            }
            html.append("</ul>\n");
        }
        html.append("</section>\n");

        html.append("<section class=\"grid\">\n");
        for (AssetItem item : manifest.items()) {
            appendCard(html, item, files.get(item.texturePath()));
        }
        html.append("</section>\n");
        html.append("<footer>Generated by Octant asset pipeline · 无需客户端即可评审 · 贴图以原始 PNG base64 内联</footer>\n");
        html.append("</main>\n</body>\n</html>\n");
        return html.toString();
    }

    private static void appendCard(StringBuilder html, AssetItem item, byte[] texture) {
        html.append("<article class=\"asset-card\" data-asset-id=\"").append(escapeHtml(item.id()))
                .append("\" data-rarity=\"").append(escapeHtml(item.rarity().name()))
                .append("\" style=\"--rarity: ").append(item.rarity().color()).append("\">\n");
        html.append("<div class=\"card-top\">\n");
        if (texture == null) {
            html.append("<div class=\"texture-frame missing\"><span>贴图缺失</span></div>\n");
            html.append("<div class=\"model-stage\"><div class=\"cube placeholder\">")
                    .append("<i class=\"face front\"></i><i class=\"face right\"></i><i class=\"face top\"></i>")
                    .append("</div><div class=\"model-caption\">模型示意 · 贴图缺失</div></div>\n");
        } else {
            String base64 = Base64.getEncoder().encodeToString(texture);
            String dataUri = "data:image/png;base64," + base64;
            html.append("<div class=\"texture-frame\"><img class=\"pixel\" src=\"").append(dataUri)
                    .append("\" width=\"128\" height=\"128\" alt=\"").append(escapeHtml(item.displayName()))
                    .append(" 贴图\"></div>\n");
            html.append("<div class=\"model-stage\"><div class=\"cube\" style=\"--tex: url('")
                    .append(dataUri).append("')\">")
                    .append("<i class=\"face front\"></i><i class=\"face right\"></i><i class=\"face top\"></i>")
                    .append("</div><div class=\"model-caption\">模型示意 · minecraft:item/generated</div></div>\n");
        }
        html.append("</div>\n");
        html.append("<div class=\"card-body\">\n");
        html.append("<div class=\"card-head\"><span class=\"badge\">").append(escapeHtml(item.rarity().displayName()))
                .append(" <small>").append(escapeHtml(item.rarity().name())).append("</small></span>")
                .append("<span class=\"swatch\" title=\"").append(item.rarity().color()).append("\"></span></div>\n");
        html.append("<h2>").append(escapeHtml(item.displayName())).append("</h2>\n");
        html.append("<code class=\"asset-id\">").append(escapeHtml(item.id())).append("</code>\n");
        html.append("<dl class=\"paths\">\n");
        html.append("<dt>物品定义</dt><dd><code>").append(escapeHtml(item.itemDefinitionPath())).append("</code></dd>\n");
        html.append("<dt>模型</dt><dd><code>").append(escapeHtml(item.modelPath())).append("</code></dd>\n");
        html.append("<dt>贴图</dt><dd><code>").append(escapeHtml(item.texturePath())).append("</code></dd>\n");
        html.append("<dt>稀有度色</dt><dd><code>").append(item.rarity().color()).append("</code></dd>\n");
        html.append("</dl>\n</div>\n</article>\n");
    }

    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * PNG 头与关键块的最小解析结果；只读取尺寸、色彩类型与透明信息，不做像素解码。
     */
    record PngInfo(boolean valid, String reason, int width, int height,
                   int colorType, int bitDepth, boolean hasAlpha) {

        static PngInfo parse(byte[] bytes) {
            if (bytes == null || bytes.length < 33) {
                return invalid("file is too short to be a PNG");
            }
            for (int index = 0; index < PNG_SIGNATURE.length; index++) {
                if (bytes[index] != PNG_SIGNATURE[index]) {
                    return invalid("invalid PNG signature");
                }
            }
            String firstType = new String(bytes, 12, 4, StandardCharsets.ISO_8859_1);
            if (!"IHDR".equals(firstType)) {
                return invalid("first PNG chunk is not IHDR");
            }
            long width = readU32(bytes, 16);
            long height = readU32(bytes, 20);
            if (width < 1L || height < 1L || width > 4096L || height > 4096L) {
                return invalid("invalid PNG dimensions: " + width + "x" + height);
            }
            int bitDepth = bytes[24] & 0xFF;
            int colorType = bytes[25] & 0xFF;
            if (!validDepth(colorType, bitDepth)) {
                return invalid("unsupported PNG color type/bit depth: " + colorType + "/" + bitDepth);
            }
            boolean trns = false;
            boolean sawEnd = false;
            int offset = 8;
            while (offset + 12 <= bytes.length) {
                long length = readU32(bytes, offset);
                String type = new String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1);
                if (length > Integer.MAX_VALUE || offset + 12L + length > bytes.length) {
                    return invalid("truncated PNG chunk: " + type);
                }
                if ("tRNS".equals(type)) {
                    trns = true;
                }
                offset += 12 + (int) length;
                if ("IEND".equals(type)) {
                    sawEnd = true;
                    break;
                }
            }
            if (!sawEnd) {
                return invalid("PNG is missing IEND chunk");
            }
            boolean alpha = colorType == 4 || colorType == 6 || trns;
            return new PngInfo(true, "", (int) width, (int) height, colorType, bitDepth, alpha);
        }

        private static boolean validDepth(int colorType, int bitDepth) {
            return switch (colorType) {
                case 0 -> bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8 || bitDepth == 16;
                case 2, 4, 6 -> bitDepth == 8 || bitDepth == 16;
                case 3 -> bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8;
                default -> false;
            };
        }

        private static long readU32(byte[] bytes, int offset) {
            return ((long) (bytes[offset] & 0xFF) << 24)
                    | ((long) (bytes[offset + 1] & 0xFF) << 16)
                    | ((long) (bytes[offset + 2] & 0xFF) << 8)
                    | (long) (bytes[offset + 3] & 0xFF);
        }

        private static PngInfo invalid(String reason) {
            return new PngInfo(false, reason, 0, 0, 0, 0, false);
        }
    }

    private static final String CONTACT_SHEET_CSS = """
            <style>
            :root { color-scheme: dark; --bg:#0b0d12; --panel:#141821; --panel-2:#1b2130; --line:#293247;
                    --text:#e8ecf5; --muted:#95a0b8; --ok:#3ddc97; --bad:#ff6b6b; --warn:#ffc857; }
            * { box-sizing: border-box; }
            body { margin:0; background:radial-gradient(circle at 20% 0%, #18233a 0%, #0b0d12 46%);
                   color:var(--text); font-family:"Segoe UI", "Microsoft YaHei", system-ui, sans-serif; }
            .sheet { max-width:1280px; margin:0 auto; padding:40px 32px 56px; }
            .hero { border-bottom:1px solid var(--line); padding-bottom:24px; margin-bottom:24px; }
            .eyebrow { font-size:11px; letter-spacing:.2em; color:var(--muted); margin-bottom:10px; }
            h1 { margin:0 0 10px; font-size:34px; letter-spacing:.02em; }
            .meta { margin:0 0 14px; color:var(--muted); font-size:13px; line-height:1.8; }
            .meta code, .paths code, .path { font-family:"Cascadia Code", Consolas, monospace; font-size:12px; }
            .status { display:inline-block; padding:5px 12px; border-radius:999px; font-size:12px;
                      font-weight:700; letter-spacing:.08em; }
            .status.valid { color:#062416; background:var(--ok); }
            .status.invalid { color:#2a0505; background:var(--bad); }
            .issues { background:var(--panel); border:1px solid var(--line); border-radius:14px;
                      padding:18px 22px; margin-bottom:26px; }
            .issues h2 { margin:0 0 10px; font-size:15px; color:var(--muted); font-weight:600; }
            .issues .empty { margin:0; color:var(--ok); }
            .issues ul { margin:0; padding-left:18px; }
            .issues li { margin:6px 0; line-height:1.6; font-size:13px; }
            .issues li.error code { color:var(--bad); }
            .issues li.warning code { color:var(--warn); }
            .issues .path { color:var(--muted); word-break:break-all; }
            .grid { display:grid; grid-template-columns:repeat(auto-fill, minmax(330px, 1fr)); gap:20px; }
            .asset-card { background:linear-gradient(180deg, var(--panel-2), var(--panel));
                          border:1px solid color-mix(in srgb, var(--rarity) 55%, var(--line));
                          border-top:4px solid var(--rarity); border-radius:16px; overflow:hidden;
                          box-shadow:0 16px 34px rgba(0,0,0,.28); }
            .card-top { display:grid; grid-template-columns:1fr 1fr; gap:12px; padding:16px 16px 8px; }
            .texture-frame { aspect-ratio:1; display:flex; align-items:center; justify-content:center;
                             background-color:#0a0d14; border:1px solid var(--line); border-radius:12px;
                             background-image:linear-gradient(45deg,#121826 25%,transparent 25%,transparent 75%,#121826 75%),
                             linear-gradient(45deg,#121826 25%,#0a0d14 25%,#0a0d14 75%,#121826 75%);
                             background-size:20px 20px; background-position:0 0,10px 10px; overflow:hidden; }
            .texture-frame.missing { color:var(--muted); font-size:13px; }
            .pixel { width:min(100%, 128px); height:auto; image-rendering:pixelated; image-rendering:crisp-edges; }
            .model-stage { display:flex; flex-direction:column; align-items:center; justify-content:center;
                           gap:8px; background:radial-gradient(circle at 50% 45%, #26314a 0%, #0a0d14 72%);
                           border:1px solid var(--line); border-radius:12px; perspective:420px; min-height:150px; padding:10px; }
            .cube { width:64px; height:64px; position:relative; transform-style:preserve-3d;
                    transform:rotateX(-24deg) rotateY(45deg); }
            .face { position:absolute; width:64px; height:64px; background-image:var(--tex);
                    background-size:100% 100%; image-rendering:pixelated; border:1px solid rgba(255,255,255,.22); }
            .face.front { transform:translateZ(32px); }
            .face.right { transform:rotateY(90deg) translateZ(32px); filter:brightness(.72); }
            .face.top { transform:rotateX(90deg) translateZ(32px); filter:brightness(1.18); }
            .cube.placeholder .face { background-image:linear-gradient(135deg,#2b3854,#151b29); }
            .model-caption { font-size:10px; color:var(--muted); text-align:center; }
            .card-body { padding:8px 18px 20px; }
            .card-head { display:flex; align-items:center; justify-content:space-between; margin-bottom:4px; }
            .badge { display:inline-block; padding:3px 10px; border-radius:999px; font-size:12px; font-weight:700;
                     color:#0a0d12; background:var(--rarity); }
            .badge small { opacity:.72; font-weight:600; letter-spacing:.05em; }
            .swatch { width:14px; height:14px; border-radius:50%; background:var(--rarity);
                      box-shadow:0 0 12px var(--rarity); }
            .asset-card h2 { margin:6px 0 2px; font-size:20px; }
            .asset-id { color:var(--muted); }
            .paths { display:grid; grid-template-columns:auto 1fr; gap:4px 10px; margin:14px 0 0;
                     padding-top:12px; border-top:1px dashed var(--line); }
            .paths dt { color:var(--muted); font-size:11px; }
            .paths dd { margin:0; word-break:break-all; }
            footer { margin-top:28px; color:var(--muted); font-size:11px; border-top:1px solid var(--line); padding-top:14px; }
            </style>
            """;
}
