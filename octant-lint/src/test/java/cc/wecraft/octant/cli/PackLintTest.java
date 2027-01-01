package cc.wecraft.octant.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackLintTest {

    @Test
    void referencePackPassesFullPackStrictLint() {
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(
                TestSupport.referencePackRoot(), "examples/reference-pack");
        LintReport report = analysis.report();
        assertEquals(10, report.filesScanned());
        assertEquals(7, report.skillsLoaded());
        assertEquals(3, report.animationsLoaded());
        assertEquals(11, report.presetCount());
        assertEquals(5, report.recipesLoaded());
        assertEquals(5, report.assetsLoaded());
        assertEquals(0, report.errorCount(), () -> report.formatText(true, "test"));
        assertEquals(0, report.warningCount(), () -> report.formatText(true, "test"));
        assertTrue(report.ok(true));
        assertEquals(0, report.exitCode(true));
        assertTrue(report.issues().isEmpty(), () -> report.formatText(false, "test"));
        String text = report.formatText(true, "1.4.0");
        assertTrue(text.contains("files=10 skills=7 animations=3 presets=11 recipes=5 assets=5 errors=0 warnings=0"), text);
        String json = report.toJson(true, "1.4.0");
        assertTrue(json.contains("\"recipes\": 5"), json);
        assertTrue(json.contains("\"assets\": 5"), json);
        assertTrue(json.contains("\"ok\": true"), json);
    }

    @Test
    void badFixtureCountsAndCrossHintsStayScoped(@TempDir Path temp) throws IOException {
        OfflineWorkspace.Analysis analysis = TestSupport.analyzeBad();
        LintReport report = analysis.report();
        assertEquals(17, report.filesScanned());
        assertEquals(11, report.skillsLoaded());
        assertEquals(1, report.recipesLoaded());
        assertEquals(3, report.assetsLoaded());
        assertFalse(report.ok(false));

        List<LintIssue> cross = report.issues().stream()
                .filter(issue -> issue.file().equals("action/skills/cross.yml"))
                .toList();
        assertEquals(2, cross.size(), () -> cross.toString());
        LintIssue unknown = cross.stream()
                .filter(issue -> issue.code().equals("LINT_CUSTOM_ITEM_UNKNOWN")).findFirst().orElseThrow();
        assertEquals(LintIssue.Severity.WARNING, unknown.severity());
        assertEquals("skills.unknown_item.trigger.item", unknown.path());
        assertEquals(18, unknown.line());
        assertTrue(unknown.message().contains("badns:ghost"), unknown.message());
        assertTrue(unknown.suggestion().contains("badns:star"), unknown.suggestion());
        assertTrue(unknown.suggestion().contains("badns:good_item"), unknown.suggestion());
        assertFalse(unknown.suggestion().contains("mmoitems"), unknown.suggestion());
        LintIssue material = cross.stream()
                .filter(issue -> issue.code().equals("LINT_CUSTOM_ITEM_MATERIAL")).findFirst().orElseThrow();
        assertEquals(LintIssue.Severity.WARNING, material.severity());
        assertEquals("skills.known_item.pipeline[0].give-item.material", material.path());
        assertEquals(13, material.line());
        assertTrue(material.message().contains("badns:blade"), material.message());

        // 只告警不误报：自定义命名空间内未知键才提示；已知键/外部命名空间/无声明命名空间不产生提示。
        String root = TestSupport.badRoot().toString();
        CliRun known = run("simulate", "--root", root, "--skill", "crosscheck/known_item", "--json");
        assertEquals(0, known.code(), known.err());
        assertTrue(known.err().contains("提示："), known.err());
        assertTrue(known.err().contains("LINT_CUSTOM_ITEM_MATERIAL"), known.err());
        assertFalse(known.err().contains("LINT_CUSTOM_ITEM_UNKNOWN"), known.err());
        assertTrue(known.out().contains("\"success\": true"), known.out());

        CliRun unknownRun = run("simulate", "--root", root, "--skill", "crosscheck/unknown_item", "--json");
        assertEquals(0, unknownRun.code(), unknownRun.err());
        assertTrue(unknownRun.err().contains("提示："), unknownRun.err());
        assertTrue(unknownRun.err().contains("LINT_CUSTOM_ITEM_UNKNOWN"), unknownRun.err());
        assertTrue(unknownRun.err().contains("badns:ghost"), unknownRun.err());

        CliRun external = run("simulate", "--root", root, "--skill", "crosscheck/external_item", "--json");
        assertEquals(0, external.code(), external.err());
        assertFalse(external.err().contains("提示："), external.err());
        assertTrue(external.err().isBlank(), external.err());

        // 对照：clean 无配方/资源包时，技能里的自定义命名空间键不会被告警（hints 为空）。
        Path workspace = TestSupport.copyClean(temp.resolve("workspace"));
        Files.writeString(workspace.resolve("action").resolve("skills").resolve("custom.yml"),
                """
                schema-version: 1
                module: action
                namespace: custom
                skills:
                  loose:
                    trigger:
                      type: right-click
                      item: otherns:unknown
                    target: self
                    pipeline:
                      - damage:
                          amount: 1
                """,
                StandardCharsets.UTF_8);
        CliRun loose = run("lint", "--strict", "--json", workspace.toString());
        assertEquals(0, loose.code(), loose.out() + loose.err());
        assertFalse(loose.out().contains("LINT_CUSTOM_ITEM_UNKNOWN"), loose.out());
    }

    @Test
    void invalidManifestReportsMappedPathAndLine(@TempDir Path temp) throws IOException {
        Path source = TestSupport.referencePackRoot();

        Path unknownKey = TestSupport.copyTree(source, temp.resolve("unknown-key"));
        Path manifest = unknownKey.resolve("resourcepack").resolve("manifest.yml");
        Files.writeString(manifest, Files.readString(manifest, StandardCharsets.UTF_8) + "extra-key: 1\n",
                StandardCharsets.UTF_8);
        LintReport unknownReport = OfflineWorkspace.analyze(unknownKey, "unknown-key").report();
        LintIssue unknown = onlyIssue(unknownReport, "ASSET_MANIFEST_INVALID");
        assertEquals(LintIssue.Severity.ERROR, unknown.severity());
        assertEquals("resourcepack/manifest.yml", unknown.file());
        assertEquals("", unknown.path());
        assertEquals(20, unknown.line());
        assertTrue(unknown.message().contains("manifest has unknown key: extra-key"), unknown.message());
        assertEquals(0, unknownReport.assetsLoaded());
        assertFalse(unknownReport.ok(false));

        Path badRarity = TestSupport.copyTree(source, temp.resolve("bad-rarity"));
        Path rarityManifest = badRarity.resolve("resourcepack").resolve("manifest.yml");
        Files.writeString(rarityManifest,
                Files.readString(rarityManifest, StandardCharsets.UTF_8)
                        .replaceFirst("rarity: rare", "rarity: mythic"),
                StandardCharsets.UTF_8);
        LintReport rarityReport = OfflineWorkspace.analyze(badRarity, "bad-rarity").report();
        LintIssue rarity = onlyIssue(rarityReport, "ASSET_MANIFEST_INVALID");
        assertEquals("resourcepack/manifest.yml", rarity.file());
        assertEquals("items[0].rarity", rarity.path());
        assertEquals(7, rarity.line());
        assertTrue(rarity.message().contains("mythic"), rarity.message());

        Path duplicate = TestSupport.copyTree(source, temp.resolve("duplicate-id"));
        Path dupManifest = duplicate.resolve("resourcepack").resolve("manifest.yml");
        Files.writeString(dupManifest,
                Files.readString(dupManifest, StandardCharsets.UTF_8)
                        .replace("id: reference:astral_focus", "id: reference:warden_blade"),
                StandardCharsets.UTF_8);
        LintReport dupReport = OfflineWorkspace.analyze(duplicate, "duplicate-id").report();
        LintIssue dup = onlyIssue(dupReport, "ASSET_MANIFEST_INVALID");
        assertEquals(1, dup.line());
        assertTrue(dup.message().contains("duplicate asset id: reference:warden_blade"), dup.message());
    }

    @Test
    void assetBudgetsAndPackMetaAndOrphanSeverity(@TempDir Path temp) throws IOException {
        Path source = TestSupport.referencePackRoot();

        Path tight = TestSupport.copyTree(source, temp.resolve("tight-budget"));
        Path modules = tight.resolve("modules");
        Files.createDirectories(modules);
        Files.writeString(modules.resolve("resourcepack.yml"),
                """
                schema-version: 1
                module: resourcepack
                assets:
                  max-texture-bytes: 10
                  max-pack-bytes: 8388608
                """,
                StandardCharsets.UTF_8);
        LintReport tightReport = OfflineWorkspace.analyze(tight, "tight-budget").report();
        assertEquals(11, tightReport.filesScanned());
        assertEquals(5, tightReport.assetsLoaded());
        assertEquals(5, tightReport.errorCount(), () -> tightReport.formatText(false, "test"));
        assertEquals(5, countCode(tightReport, "TEXTURE_TOO_LARGE"));
        assertTrue(tightReport.issues().stream().filter(issue -> issue.code().equals("TEXTURE_TOO_LARGE"))
                .allMatch(issue -> issue.severity() == LintIssue.Severity.ERROR && issue.line() == 1
                        && issue.file().startsWith("resourcepack/assets/reference/textures/item/")));

        Path badBudget = TestSupport.copyTree(source, temp.resolve("bad-budget"));
        Files.createDirectories(badBudget.resolve("modules"));
        Files.writeString(badBudget.resolve("modules").resolve("resourcepack.yml"),
                """
                schema-version: 1
                module: resourcepack
                assets:
                  max-texture-bytes: 0
                  max-pack-bytes: -5
                """,
                StandardCharsets.UTF_8);
        LintReport budgetReport = OfflineWorkspace.analyze(badBudget, "bad-budget").report();
        assertEquals(11, budgetReport.filesScanned());
        assertEquals(2, countCode(budgetReport, "LINT_RANGE"), () -> budgetReport.formatText(false, "test"));
        assertEquals(0, countCode(budgetReport, "TEXTURE_TOO_LARGE"));
        assertTrue(budgetReport.issues().stream().allMatch(issue -> issue.file().equals("modules/resourcepack.yml")
                && issue.line() > 0 && issue.path().startsWith("assets.max-")));

        Path noMeta = TestSupport.copyTree(source, temp.resolve("no-meta"));
        Files.delete(noMeta.resolve("resourcepack").resolve("pack.mcmeta"));
        LintReport noMetaReport = OfflineWorkspace.analyze(noMeta, "no-meta").report();
        LintIssue missingMeta = onlyIssue(noMetaReport, "PACK_MCMETA_MISSING");
        assertEquals("resourcepack/pack.mcmeta", missingMeta.file());
        assertEquals(1, missingMeta.line());
        assertFalse(noMetaReport.ok(false));

        Path badMeta = TestSupport.copyTree(source, temp.resolve("bad-meta"));
        Files.writeString(badMeta.resolve("resourcepack").resolve("pack.mcmeta"), "{}", StandardCharsets.UTF_8);
        LintReport badMetaReport = OfflineWorkspace.analyze(badMeta, "bad-meta").report();
        LintIssue meta = onlyIssue(badMetaReport, "PACK_MCMETA_INVALID");
        assertEquals("pack", meta.path());
        assertEquals(1, meta.line());
        assertFalse(badMetaReport.ok(false));

        Path orphan = TestSupport.copyTree(source, temp.resolve("orphan"));
        Path textures = orphan.resolve("resourcepack").resolve("assets").resolve("reference")
                .resolve("textures").resolve("item");
        Files.copy(textures.resolve("star_essence.png"), textures.resolve("orphan_extra.png"));
        CliRun normal = run("lint", "--json", orphan.toString());
        assertEquals(0, normal.code(), normal.out() + normal.err());
        assertTrue(normal.out().contains("\"errors\": 0"), normal.out());
        assertTrue(normal.out().contains("\"warnings\": 1"), normal.out());
        assertTrue(normal.out().contains("ORPHAN_TEXTURE"), normal.out());
        CliRun strict = run("lint", "--strict", "--json", orphan.toString());
        assertEquals(1, strict.code(), strict.out());
        assertTrue(strict.out().contains("\"ok\": false"), strict.out());
    }

    @Test
    void resourcepackDirectoryWithoutManifestIsError(@TempDir Path temp) throws IOException {
        Path workspace = TestSupport.copyClean(temp.resolve("workspace"));
        Files.createDirectories(workspace.resolve("resourcepack"));
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(workspace, "workspace");
        LintReport report = analysis.report();
        assertEquals(7, report.filesScanned());
        assertEquals(0, report.assetsLoaded());
        LintIssue issue = onlyIssue(report, "LINT_MISSING_FIELD");
        assertEquals("resourcepack/manifest.yml", issue.file());
        assertEquals(1, issue.line());
        assertEquals(0, countCode(report, "LINT_NO_FILES"));
    }

    @Test
    void miniJsonIsStrictAboutDuplicatesTrailingAndNesting() {
        Object parsed = MiniJson.parse("{\"a\": [1, 2.5, true, null, \"x\\n\"], \"b\": {\"c\": -3e2}}");
        assertTrue(parsed instanceof java.util.Map<?, ?>);
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"a\": 1, \"a\": 2}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"a\": 1} trailing"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("[1, 2,]"));
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 70; i++) {
            deep.append('[');
        }
        deep.append('1');
        for (int i = 0; i < 70; i++) {
            deep.append(']');
        }
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse(deep.toString()));
    }

    private static int countCode(LintReport report, String code) {
        return (int) report.issues().stream().filter(issue -> issue.code().equals(code)).count();
    }

    private static LintIssue onlyIssue(LintReport report, String code) {
        List<LintIssue> matches = report.issues().stream().filter(issue -> issue.code().equals(code)).toList();
        assertEquals(1, matches.size(), () -> "期望恰好 1 条 " + code + "，实际：" + report.formatText(false, "test"));
        return matches.get(0);
    }

    private record CliRun(int code, String out, String err) {
    }

    private static CliRun run(String... args) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        int code = OctantLint.run(args, out, err);
        return new CliRun(code, outBytes.toString(StandardCharsets.UTF_8), errBytes.toString(StandardCharsets.UTF_8));
    }
}
