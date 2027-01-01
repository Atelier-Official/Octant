package cc.wecraft.octant.internal.resourcepack;

import cc.wecraft.octant.api.resourcepack.AssetIssue;
import cc.wecraft.octant.api.resourcepack.AssetIssueSeverity;
import cc.wecraft.octant.api.resourcepack.AssetItem;
import cc.wecraft.octant.api.resourcepack.AssetLimits;
import cc.wecraft.octant.api.resourcepack.AssetManifest;
import cc.wecraft.octant.api.resourcepack.AssetRarity;
import cc.wecraft.octant.api.resourcepack.AssetValidationReport;
import cc.wecraft.octant.api.resourcepack.ResourcePack;
import cc.wecraft.octant.api.resourcepack.ResourcePackBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v1 资产管线：清单解析、命名约定、PNG 校验、孤儿贴图、体积预算与 contact sheet。
 */
class SimpleResourcePackAssetServiceTest {

    @TempDir
    Path temp;

    private final SimpleResourcePackAssetService service = new SimpleResourcePackAssetService();

    @Test
    void raritySpecMatchesDocumentedPalette() {
        assertEquals("普通", AssetRarity.COMMON.displayName());
        assertEquals("#BFC4CC", AssetRarity.COMMON.color());
        assertEquals("精良", AssetRarity.UNCOMMON.displayName());
        assertEquals("#4CAF50", AssetRarity.UNCOMMON.color());
        assertEquals("稀有", AssetRarity.RARE.displayName());
        assertEquals("#3B82F6", AssetRarity.RARE.color());
        assertEquals("史诗", AssetRarity.EPIC.displayName());
        assertEquals("#A855F7", AssetRarity.EPIC.color());
        assertEquals("传说", AssetRarity.LEGENDARY.displayName());
        assertEquals("#F59E0B", AssetRarity.LEGENDARY.color());
        assertEquals(AssetRarity.LEGENDARY, AssetRarity.parse("  LeGeNdArY "));
        assertThrows(IllegalArgumentException.class, () -> AssetRarity.parse(""));
        assertThrows(IllegalArgumentException.class, () -> AssetRarity.parse("mythic"));
    }

    @Test
    void itemDerivesConventionalPathsAndRejectsInvalidIds() {
        AssetItem item = new AssetItem("  veyra:flame_blade  ", "  焚天刃  ", AssetRarity.LEGENDARY);
        assertEquals("veyra:flame_blade", item.id());
        assertEquals("焚天刃", item.displayName());
        assertEquals("veyra", item.namespace());
        assertEquals("flame_blade", item.path());
        assertEquals("assets/veyra/items/flame_blade.json", item.itemDefinitionPath());
        assertEquals("assets/veyra/models/item/flame_blade.json", item.modelPath());
        assertEquals("assets/veyra/textures/item/flame_blade.png", item.texturePath());
        assertEquals("veyra:item/flame_blade", item.modelId());
        assertEquals("veyra:item/flame_blade", item.textureId());
        assertTrue(AssetItem.isValidId("my_plugin.v2:chair_01"));
        for (String invalid : List.of("", "Flame_Blade", "veyra:Flame", "veyra:flame-blade",
                "veyra:1bad", "a:b:c", "veyra:", ":chair", "veyra:chair!", "a b:c")) {
            assertFalse(AssetItem.isValidId(invalid), invalid);
            assertThrows(IllegalArgumentException.class, () -> new AssetItem(invalid, "x", AssetRarity.RARE), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> new AssetItem("veyra:chair", "  ", AssetRarity.RARE));
        assertThrows(IllegalArgumentException.class,
                () -> new AssetItem("veyra:chair", "x".repeat(65), AssetRarity.RARE));
        assertThrows(NullPointerException.class, () -> new AssetItem("veyra:chair", "椅子", null));
    }

    @Test
    void manifestRejectsDuplicatesEmptyAndInvalidHeader() {
        AssetItem first = new AssetItem("veyra:chair", "椅子", AssetRarity.COMMON);
        AssetManifest manifest = new AssetManifest("veya_set", "  会审样本  ", List.of(first));
        assertEquals("会审样本", manifest.title());
        assertEquals(1, manifest.size());
        assertThrows(IllegalArgumentException.class,
                () -> new AssetManifest("veya_set", "标题", List.of(first, first)));
        assertThrows(IllegalArgumentException.class,
                () -> new AssetManifest("veya_set", "标题", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new AssetManifest("Bad Id", "标题", List.of(first)));
        assertThrows(IllegalArgumentException.class,
                () -> new AssetManifest("veya_set", "x".repeat(129), List.of(first)));
        assertThrows(NullPointerException.class,
                () -> new AssetManifest("veya_set", "标题", null));
    }

    @Test
    void validManifestAndPackPasses() throws IOException {
        AssetManifest manifest = threeItemManifest();
        ResourcePack pack = pack(manifest, item -> switch (item.path()) {
            case "blade" -> png(16, 16, BufferedImage.TYPE_INT_ARGB);
            case "lantern" -> png(32, 32, BufferedImage.TYPE_INT_ARGB);
            default -> png(64, 64, BufferedImage.TYPE_INT_ARGB);
        }, Map.of());
        AssetValidationReport report = service.validate(manifest, pack);
        assertTrue(report.valid(), () -> report.issues().toString());
        assertEquals(0, report.errorCount());
        assertEquals(0, report.warningCount());
        assertEquals(3, report.items());
        assertEquals(3, report.textures());
        assertEquals(pack.files().values().stream().mapToLong(bytes -> bytes.length).sum(), report.packBytes());
        assertEquals(AssetLimits.DEFAULT_MAX_PACK_BYTES, report.budgetBytes());
        assertTrue(report.issues().isEmpty());
        assertFalse(report.hasIssue("ORPHAN_TEXTURE"));
    }

    @Test
    void missingFilesReportThreeErrors() {
        AssetManifest manifest = new AssetManifest("missing", "缺失样本", List.of(
                new AssetItem("veyra:missing", "缺失物品", AssetRarity.RARE)));
        ResourcePack pack = ResourcePackBuilder.named("missing_pack").build();
        AssetValidationReport report = service.validate(manifest, pack);
        assertFalse(report.valid());
        assertEquals(3, report.errorCount());
        assertEquals(0, report.warningCount());
        assertEquals(3, report.count("MISSING_ITEM_DEFINITION")
                + report.count("MISSING_MODEL") + report.count("MISSING_TEXTURE"));
        assertEquals("assets/veyra/items/missing.json", issue(report, "MISSING_ITEM_DEFINITION").path());
        assertEquals("assets/veyra/models/item/missing.json", issue(report, "MISSING_MODEL").path());
        assertEquals("assets/veyra/textures/item/missing.png", issue(report, "MISSING_TEXTURE").path());
        assertEquals(0, report.textures());
    }

    @Test
    void orphanTextureWarnsButStaysValid() throws IOException {
        AssetManifest manifest = new AssetManifest("orphan", "孤儿贴图", List.of(
                new AssetItem("veyra:lantern", "提灯", AssetRarity.EPIC)));
        byte[] extra = png(16, 16, BufferedImage.TYPE_INT_ARGB);
        ResourcePack pack = pack(manifest, item -> png(16, 16, BufferedImage.TYPE_INT_ARGB),
                Map.of("assets/veyra/textures/item/orphan.png", extra));
        AssetValidationReport report = service.validate(manifest, pack);
        assertTrue(report.valid(), () -> report.issues().toString());
        assertEquals(1, report.warningCount());
        AssetIssue orphan = issue(report, "ORPHAN_TEXTURE");
        assertEquals(AssetIssueSeverity.WARNING, orphan.severity());
        assertEquals("assets/veyra/textures/item/orphan.png", orphan.path());
        assertFalse(report.hasIssue("PACK_NEAR_BUDGET"));
    }

    @Test
    void textureReferencedByModelJsonIsNotOrphan() throws IOException {
        AssetManifest manifest = new AssetManifest("referenced", "模型引用", List.of(
                new AssetItem("veyra:lantern", "提灯", AssetRarity.EPIC)));
        byte[] extra = png(16, 16, BufferedImage.TYPE_INT_ARGB);
        String model = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"veyra:item/extra\"}}";
        Map<String, byte[]> extraFiles = new LinkedHashMap<>();
        extraFiles.put("assets/veyra/textures/item/extra.png", extra);
        extraFiles.put("assets/veyra/models/item/extra.json", model.getBytes(StandardCharsets.UTF_8));
        ResourcePack pack = pack(manifest, item -> png(16, 16, BufferedImage.TYPE_INT_ARGB), extraFiles);
        AssetValidationReport report = service.validate(manifest, pack);
        assertTrue(report.valid(), () -> report.issues().toString());
        assertFalse(report.hasIssue("ORPHAN_TEXTURE"));
    }

    @Test
    void canvasSizeMustBeSquare16Or32Or64() throws IOException {
        AssetItem item = new AssetItem("veyra:badge", "徽记", AssetRarity.UNCOMMON);
        AssetManifest manifest = new AssetManifest("canvas", "画布", List.of(item));
        for (int[] size : new int[][]{{8, 8}, {16, 32}, {48, 48}, {128, 128}}) {
            ResourcePack pack = singlePack(manifest, item, png(size[0], size[1], BufferedImage.TYPE_INT_ARGB));
            AssetValidationReport report = service.validate(manifest, pack);
            assertFalse(report.valid());
            assertTrue(report.hasIssue("TEXTURE_CANVAS_SIZE"), size[0] + "x" + size[1]);
            assertFalse(report.hasIssue("TEXTURE_NO_ALPHA"), size[0] + "x" + size[1]);
        }
    }

    @Test
    void opaqueRgbAndGrayscaleTexturesAreRejected() throws IOException {
        AssetItem opaque = new AssetItem("veyra:opaque", "不透明", AssetRarity.COMMON);
        AssetManifest opaqueManifest = new AssetManifest("opaque", "不透明", List.of(opaque));
        AssetValidationReport rgb = service.validate(opaqueManifest,
                singlePack(opaqueManifest, opaque, png(16, 16, BufferedImage.TYPE_INT_RGB)));
        assertFalse(rgb.valid());
        assertTrue(rgb.hasIssue("TEXTURE_NO_ALPHA"));
        assertEquals(1, rgb.errorCount());

        AssetItem gray = new AssetItem("veyra:gray", "灰度", AssetRarity.COMMON);
        AssetManifest grayManifest = new AssetManifest("gray", "灰度", List.of(gray));
        AssetValidationReport grayscale = service.validate(grayManifest,
                singlePack(grayManifest, gray, png(16, 16, BufferedImage.TYPE_BYTE_GRAY)));
        assertFalse(grayscale.valid());
        assertTrue(grayscale.hasIssue("TEXTURE_COLOR_TYPE"));
        assertFalse(grayscale.hasIssue("TEXTURE_NO_ALPHA"));
    }

    @Test
    void rgbWithTrnsChunkIsAcceptedAsTransparent() throws IOException {
        AssetItem item = new AssetItem("veyra:keyed", "色键透明", AssetRarity.RARE);
        AssetManifest manifest = new AssetManifest("trns", "透明键", List.of(item));
        byte[] rgb = withTrnsChunk(png(16, 16, BufferedImage.TYPE_INT_RGB));
        ResourcePack pack = singlePack(manifest, item, rgb);
        AssetValidationReport report = service.validate(manifest, pack);
        assertTrue(report.valid(), () -> report.issues().toString());
        assertFalse(report.hasIssue("TEXTURE_NO_ALPHA"));
    }

    @Test
    void invalidAndTruncatedPngsAreRejected() throws IOException {
        AssetItem item = new AssetItem("veyra:broken", "损坏", AssetRarity.COMMON);
        AssetManifest manifest = new AssetManifest("broken", "损坏", List.of(item));
        AssetValidationReport notPng = service.validate(manifest,
                singlePack(manifest, item, "not a png".getBytes(StandardCharsets.UTF_8)));
        assertTrue(notPng.hasIssue("TEXTURE_INVALID_PNG"));
        assertFalse(notPng.hasIssue("TEXTURE_CANVAS_SIZE"));

        byte[] valid = png(16, 16, BufferedImage.TYPE_INT_ARGB);
        byte[] truncated = java.util.Arrays.copyOf(valid, 20);
        AssetValidationReport cut = service.validate(manifest, singlePack(manifest, item, truncated));
        assertTrue(cut.hasIssue("TEXTURE_INVALID_PNG"));

        byte[] noEnd = java.util.Arrays.copyOf(valid, valid.length - 12);
        AssetValidationReport missingEnd = service.validate(manifest, singlePack(manifest, item, noEnd));
        assertTrue(missingEnd.hasIssue("TEXTURE_INVALID_PNG"));
    }

    @Test
    void oversizedTextureAndPackBudgetAreChecked() throws IOException {
        AssetManifest manifest = threeItemManifest();
        ResourcePack pack = pack(manifest, item -> png(16, 16, BufferedImage.TYPE_INT_ARGB), Map.of());
        AssetValidationReport baseline = service.validate(manifest, pack);
        long bytes = baseline.packBytes();
        long textureBytes = pack.files().get(manifest.items().get(0).texturePath()).length;

        SimpleResourcePackAssetService tinyTexture = new SimpleResourcePackAssetService(
                new AssetLimits(textureBytes - 1, AssetLimits.DEFAULT_MAX_PACK_BYTES));
        AssetValidationReport tooLarge = tinyTexture.validate(manifest, pack);
        assertTrue(tooLarge.hasIssue("TEXTURE_TOO_LARGE"));
        assertFalse(tooLarge.valid());

        long nearBudget = (long) Math.ceil(bytes / 0.9d);
        SimpleResourcePackAssetService near = new SimpleResourcePackAssetService(
                new AssetLimits(AssetLimits.DEFAULT_MAX_TEXTURE_BYTES, nearBudget));
        AssetValidationReport nearReport = near.validate(manifest, pack);
        assertTrue(nearReport.valid(), () -> nearReport.issues().toString());
        assertEquals(1, nearReport.count("PACK_NEAR_BUDGET"));
        assertEquals(AssetIssueSeverity.WARNING, issue(nearReport, "PACK_NEAR_BUDGET").severity());

        SimpleResourcePackAssetService small = new SimpleResourcePackAssetService(
                new AssetLimits(AssetLimits.DEFAULT_MAX_TEXTURE_BYTES, Math.max(1L, bytes / 2)));
        AssetValidationReport tooBig = small.validate(manifest, pack);
        assertFalse(tooBig.valid());
        assertEquals(1, tooBig.count("PACK_TOO_LARGE"));
        assertEquals("", issue(tooBig, "PACK_TOO_LARGE").path());
    }

    @Test
    void limitsRejectNonPositiveValues() {
        assertEquals(65536L, AssetLimits.DEFAULT_MAX_TEXTURE_BYTES);
        assertEquals(8L * 1024L * 1024L, AssetLimits.DEFAULT_MAX_PACK_BYTES);
        assertEquals(AssetLimits.defaults(), new AssetLimits(65536L, 8L * 1024L * 1024L));
        assertThrows(IllegalArgumentException.class, () -> new AssetLimits(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new AssetLimits(1, 0));
    }

    @Test
    void loadsManifestYamlAndPreservesOrder() throws IOException {
        Path file = temp.resolve("assets/manifest.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                schema-version: 1
                manifest: veyra_core
                title: "Veyra 核心资产"
                items:
                  - id: veyra:flame_blade
                    display-name: "焚天刃"
                    rarity: legendary
                  - id: veyra:moon_lantern
                    display-name: "月华灯"
                    rarity: uncommon
                """, StandardCharsets.UTF_8);
        AssetManifest manifest = service.loadManifest(file);
        assertEquals("veyra_core", manifest.id());
        assertEquals("Veyra 核心资产", manifest.title());
        assertEquals(2, manifest.size());
        assertEquals("veyra:flame_blade", manifest.items().get(0).id());
        assertEquals(AssetRarity.LEGENDARY, manifest.items().get(0).rarity());
        assertEquals("veyra:moon_lantern", manifest.items().get(1).id());
        assertEquals(AssetRarity.UNCOMMON, manifest.items().get(1).rarity());
        assertThrows(IOException.class, () -> service.loadManifest(temp.resolve("missing.yml")));
    }

    @Test
    void rejectsInvalidManifestYaml() throws IOException {
        Path file = temp.resolve("manifest.yml");
        List<String> invalid = List.of(
                "- not-a-map\n",
                "schema-version: 2\nmanifest: x\ntitle: t\nitems:\n  - id: a:b\n    display-name: d\n    rarity: rare\n",
                "schema-version: 1\nmanifest: x\ntitle: t\nitems:\n  - id: a:b\n    display-name: d\n    rarity: rare\nunknown: 1\n",
                "schema-version: 1\nmanifest: Bad Id\ntitle: t\nitems:\n  - id: a:b\n    display-name: d\n    rarity: rare\n",
                "schema-version: 1\nmanifest: x\ntitle: \"\"\nitems:\n  - id: a:b\n    display-name: d\n    rarity: rare\n",
                "schema-version: 1\nmanifest: x\ntitle: t\nitems: []\n",
                "schema-version: 1\nmanifest: x\ntitle: t\nitems:\n  - id: a:b\n    display-name: d\n    rarity: mythic\n",
                "schema-version: 1\nmanifest: x\ntitle: t\nitems:\n  - id: a:b\n    display-name: d\n    rarity: rare\n    extra: 1\n",
                "schema-version: 1\nmanifest: x\ntitle: t\nitems:\n  - id: a:b\n    display-name: d\n    rarity: rare\n  - id: a:b\n    display-name: e\n    rarity: common\n",
                "schema-version: 1\nmanifest: x\ntitle: t\nitems:\n  - id: a:b\n    rarity: rare\n");
        for (String yaml : invalid) {
            Files.writeString(file, yaml, StandardCharsets.UTF_8);
            assertThrows(IllegalArgumentException.class, () -> service.loadManifest(file), yaml);
        }
        Files.writeString(file, "schema-version: [\n", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> service.loadManifest(file));
    }

    @Test
    void contactSheetIsSelfContainedEscapedAndDeterministic() throws IOException {
        AssetManifest manifest = new AssetManifest("sheet_check", "<Sheet & \"x\">", List.of(
                new AssetItem("veyra:flame_blade", "<b>焚天刃</b>", AssetRarity.LEGENDARY),
                new AssetItem("veyra:pebble", "河岸石子", AssetRarity.COMMON)));
        ResourcePack pack = pack(manifest, item -> png(16, 16, BufferedImage.TYPE_INT_ARGB), Map.of());
        AssetValidationReport report = service.validate(manifest, pack);
        Path first = temp.resolve("preview/contact.html");
        Path written = service.writeContactSheet(manifest, pack, report, first);
        assertEquals(first.toAbsolutePath().normalize(), written);
        String html = Files.readString(written, StandardCharsets.UTF_8);
        assertTrue(html.startsWith("<!doctype html>"));
        assertTrue(html.contains("&lt;Sheet &amp; &quot;x&quot;&gt;"));
        assertTrue(html.contains("&lt;b&gt;焚天刃&lt;/b&gt;"));
        assertFalse(html.contains("<b>焚天刃</b>"));
        assertEquals(2, count(html, "class=\"asset-card\""));
        assertEquals(2, count(html, "class=\"pixel\""));
        assertEquals(4, count(html, "data:image/png;base64,"));
        assertTrue(html.contains("#F59E0B"));
        assertTrue(html.contains("#BFC4CC"));
        assertTrue(html.contains("校验通过 VALID"));
        assertTrue(html.contains("minecraft:item/generated"));
        assertTrue(html.contains("无校验问题"));
        assertTrue(html.contains("assets/veyra/items/flame_blade.json"));
        assertTrue(html.contains("assets/veyra/textures/item/pebble.png"));
        assertFalse(html.contains("http://"));
        assertFalse(html.contains("https://"));
        assertFalse(Files.exists(temp.resolve("preview/contact.html.tmp")));

        Path second = temp.resolve("preview/contact-2.html");
        service.writeContactSheet(manifest, pack, report, second);
        assertEquals(Files.readString(written, StandardCharsets.UTF_8),
                Files.readString(second, StandardCharsets.UTF_8));
    }

    @Test
    void contactSheetRendersIssuesAndMissingTexturePlaceholder() throws IOException {
        AssetItem item = new AssetItem("veyra:missing", "缺失物品", AssetRarity.EPIC);
        AssetManifest manifest = new AssetManifest("broken_sheet", "损坏样本", List.of(item));
        ResourcePack pack = ResourcePackBuilder.named("broken_pack").build();
        AssetValidationReport report = service.validate(manifest, pack);
        Path output = temp.resolve("broken.html");
        service.writeContactSheet(manifest, pack, report, output);
        String html = Files.readString(output, StandardCharsets.UTF_8);
        assertTrue(html.contains("需修正 INVALID"));
        assertTrue(html.contains("MISSING_ITEM_DEFINITION"));
        assertTrue(html.contains("MISSING_MODEL"));
        assertTrue(html.contains("MISSING_TEXTURE"));
        assertTrue(html.contains("贴图缺失"));
        assertTrue(html.contains("cube placeholder"));
        assertEquals(1, count(html, "class=\"asset-card\""));
        assertEquals(0, count(html, "class=\"pixel\""));
        assertEquals(0, count(html, "data:image/png;base64,"));
    }

    private static AssetManifest threeItemManifest() {
        return new AssetManifest("three_items", "三件套", List.of(
                new AssetItem("veyra:blade", "长刃", AssetRarity.LEGENDARY),
                new AssetItem("veyra:lantern", "提灯", AssetRarity.EPIC),
                new AssetItem("veyra:pebble", "石子", AssetRarity.COMMON)));
    }

    @FunctionalInterface
    private interface TextureFactory {
        byte[] create(AssetItem item) throws IOException;
    }

    private static ResourcePack pack(AssetManifest manifest, TextureFactory textures,
                                     Map<String, byte[]> extraFiles) throws IOException {
        ResourcePackBuilder builder = ResourcePackBuilder.named("test_pack")
                .packFormat(75)
                .supportedFormats(75, 99)
                .description("asset service test");
        for (AssetItem item : manifest.items()) {
            builder.itemModel(item.namespace(), item.path(), item.modelId());
            builder.itemGeneratedModel(item.namespace(), "item/" + item.path(), item.textureId());
            builder.file(item.texturePath(), textures.create(item));
        }
        for (Map.Entry<String, byte[]> entry : extraFiles.entrySet()) {
            builder.file(entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    private static ResourcePack singlePack(AssetManifest manifest, AssetItem item, byte[] texture) throws IOException {
        return pack(manifest, ignored -> texture, Map.of());
    }

    private static AssetIssue issue(AssetValidationReport report, String code) {
        AssetIssue found = report.issues().stream()
                .filter(issue -> issue.code().equals(code))
                .findFirst().orElse(null);
        assertNotNull(found, () -> "missing issue " + code + " in " + report.issues());
        return found;
    }

    private static byte[] png(int width, int height, int imageType) throws IOException {
        BufferedImage image = new BufferedImage(width, height, imageType);
        Graphics2D graphics = image.createGraphics();
        try {
            if (imageType == BufferedImage.TYPE_BYTE_GRAY) {
                graphics.setColor(new Color(120, 120, 120));
                graphics.fillRect(0, 0, width, height);
            } else {
                graphics.setColor(new Color(0x3B82F6));
                graphics.fillRect(width / 4, height / 4, Math.max(1, width / 2), Math.max(1, height / 2));
            }
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", output), "PNG writer");
        return output.toByteArray();
    }

    /**
     * 在 IHDR 之后插入 tRNS 块（RGB 3 样本）；CRC 由 type+data 计算，生成合法 PNG。
     */
    private static byte[] withTrnsChunk(byte[] png) throws IOException {
        assertTrue(png.length > 33);
        byte[] typeAndData = new byte[]{
                't', 'R', 'N', 'S',
                0, 0, 0, 0, 0, 0
        };
        CRC32 crc = new CRC32();
        crc.update(typeAndData);
        long value = crc.getValue();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(png, 0, 33);
        out.write(new byte[]{0, 0, 0, 6});
        out.write(typeAndData);
        out.write(new byte[]{
                (byte) (value >>> 24), (byte) (value >>> 16),
                (byte) (value >>> 8), (byte) value
        });
        out.write(png, 33, png.length - 33);
        return out.toByteArray();
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
