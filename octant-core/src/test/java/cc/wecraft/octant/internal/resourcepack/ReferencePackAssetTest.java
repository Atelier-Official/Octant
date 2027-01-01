package cc.wecraft.octant.internal.resourcepack;

import cc.wecraft.octant.api.resourcepack.AssetManifest;
import cc.wecraft.octant.api.resourcepack.AssetValidationReport;
import cc.wecraft.octant.api.resourcepack.ResourcePack;
import cc.wecraft.octant.api.resourcepack.ResourcePackBuilder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用真实 {@link SimpleResourcePackAssetService} 校验仓库内参考内容包资源：
 * 防止 Python 离线门禁与 Java 资产服务口径分叉。
 */
class ReferencePackAssetTest {

    private static Path referencePackRoot() {
        List<Path> candidates = List.of(
                Path.of("..", "examples", "reference-pack"),
                Path.of("examples", "reference-pack"));
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized.resolve("resourcepack"))) {
                return normalized;
            }
        }
        throw new IllegalStateException("examples/reference-pack not found from " + Path.of("").toAbsolutePath());
    }

    @Test
    void referencePackManifestHasFiveItems() throws IOException {
        SimpleResourcePackAssetService service = new SimpleResourcePackAssetService();
        AssetManifest manifest = service.loadManifest(
                referencePackRoot().resolve("resourcepack").resolve("manifest.yml"));
        assertEquals("reference_pack", manifest.id());
        assertEquals("Octant 三职业参考内容包", manifest.title());
        assertEquals(5, manifest.items().size());
        assertEquals(List.of(
                "reference:warden_blade",
                "reference:astral_focus",
                "reference:ranger_bow",
                "reference:field_salve",
                "reference:star_essence"),
                manifest.items().stream().map(item -> item.id()).toList());
    }

    @Test
    void referencePackAssetsPassRealValidation() throws IOException {
        Path root = referencePackRoot().resolve("resourcepack");
        SimpleResourcePackAssetService service = new SimpleResourcePackAssetService();
        AssetManifest manifest = service.loadManifest(root.resolve("manifest.yml"));
        ResourcePackBuilder builder = ResourcePackBuilder.named("reference_pack")
                .packFormat(75)
                .supportedFormats(75, 99)
                .description("Octant three-class reference pack placeholder assets");
        Path assets = root.resolve("assets");
        int files = 0;
        try (Stream<Path> walk = Files.walk(assets)) {
            List<Path> paths = walk.filter(Files::isRegularFile).sorted().toList();
            for (Path path : paths) {
                String relative = "assets/" + assets.relativize(path).toString().replace('\\', '/');
                builder.file(relative, Files.readAllBytes(path));
                files++;
            }
        }
        assertEquals(15, files, "5 items × (definition + model + texture)");
        ResourcePack pack = builder.build();
        AssetValidationReport report = service.validate(manifest, pack);
        assertTrue(report.issues().isEmpty(), () -> "unexpected issues: " + report.issues());
        assertTrue(report.valid());
        assertEquals(0, report.errorCount());
        assertEquals(0, report.warningCount());
        assertEquals(5, report.items());
        assertEquals(5, report.textures());
    }
}
