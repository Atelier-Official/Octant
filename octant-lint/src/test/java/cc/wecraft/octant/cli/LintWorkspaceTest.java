package cc.wecraft.octant.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LintWorkspaceTest {

    @Test
    void cleanFixtureHasZeroErrorsAndWarnings() {
        OfflineWorkspace.Analysis analysis = TestSupport.analyzeClean();
        LintReport report = analysis.report();

        assertEquals(7, report.filesScanned());
        assertEquals(3, report.skillsLoaded());
        assertEquals(2, report.animationsLoaded());
        assertEquals(7, report.presetCount());
        assertEquals(0, report.recipesLoaded());
        assertEquals(0, report.assetsLoaded());
        assertEquals(0, report.errorCount(), () -> report.formatText(true, "test"));
        assertEquals(0, report.warningCount(), () -> report.formatText(true, "test"));
        assertTrue(report.ok(true));
        assertEquals(0, report.exitCode(true));
        assertTrue(report.issues().isEmpty());

        assertEquals(Set.of("clean/ember", "clean/storm", "clean/aegis"),
                new TreeSet<>(analysis.compiledSkills().keySet()));
        assertEquals(Set.of("clean/ember", "clean/storm", "clean/aegis"),
                new TreeSet<>(analysis.outcomes().stream().map(ActionLint.SkillOutcome::id).toList()));
        assertTrue(analysis.animations().containsKey("octant:ember_cast"));
        assertTrue(analysis.animations().containsKey("octant:ember_loop"));
        assertEquals(24L, analysis.animations().get("octant:ember_cast").durationTicks());

        assertEquals(64, analysis.configs().actionLimits().maxStages());
        assertEquals(16, analysis.configs().actionLimits().maxTargets());
        assertEquals(512, analysis.configs().scriptSettings().limits().maxLength());
        assertEquals(256, analysis.configs().animationSettings().limits().maxParticlesPerPlay());
    }

    @Test
    void badFixtureReportsEveryDiagnosticCodeWithFileAndLine() {
        OfflineWorkspace.Analysis analysis = TestSupport.analyzeBad();
        LintReport report = analysis.report();

        assertFalse(report.ok(false));
        assertTrue(report.errorCount() >= 50, "errors=" + report.errorCount());
        assertTrue(report.warningCount() >= 15, "warnings=" + report.warningCount());
        assertFalse(report.issues().isEmpty());
        for (LintIssue issue : report.issues()) {
            assertFalse(issue.file().isEmpty(), "问题缺少文件：" + issue);
            assertTrue(issue.line() > 0, "问题缺少行号：" + issue);
        }

        List<Expected> expected = List.of(
                new Expected(LintIssue.Severity.WARNING, "LINT_UNKNOWN_KEY", "octant.yml", "unknown-top"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "octant.yml", "modules.mystery"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "octant.yml", "modules.data"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "octant.yml", "diagnostics.command"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "modules/action.yml", "limits.extra-limit"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "modules/action.yml", "limits.max-stages"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "modules/action.yml", "limits.max-depth"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "modules/action.yml", "defaults.legacy-default"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "modules/action.yml", "triggers.fly"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "modules/action.yml", "triggers.on-attack"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "modules/action.yml", "unexpected"),
                new Expected(LintIssue.Severity.ERROR, "LINT_HEADER", "modules/script.yml", "schema-version"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "modules/script.yml", "limits.max-length"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "modules/script.yml", "limits.max-steps"),
                new Expected(LintIssue.Severity.WARNING, "LINT_DUPLICATE_ID", "modules/script.yml", "variables.whitelist[11]"),
                new Expected(LintIssue.Severity.ERROR, "LINT_INVALID_VALUE", "modules/script.yml", "variables.whitelist[12]"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "modules/script.yml", "variables.whitelist[13]"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "modules/script.yml", "variables.extra-vars"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "modules/animation.yml", "limits.max-tracks"),
                new Expected(LintIssue.Severity.ERROR, "LINT_INVALID_VALUE", "modules/animation.yml", "conflict-policy"),
                new Expected(LintIssue.Severity.WARNING, "PRESET_LIMIT", "modules/animation.yml", "presets.frost-ring.count"),
                new Expected(LintIssue.Severity.ERROR, "LINT_DUPLICATE_ID", "modules/animation.yml", "presets.octant:frost-ring"),
                new Expected(LintIssue.Severity.ERROR, "LINT_INVALID_VALUE", "modules/animation.yml", "presets.bad-shape.shape"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "modules/animation.yml", "presets.bad-param.turns"),
                new Expected(LintIssue.Severity.WARNING, "PRESET_LIMIT", "modules/animation.yml", "presets.too-many.count"),
                new Expected(LintIssue.Severity.ERROR, "LINT_MISSING_FIELD", "modules/animation.yml", "presets.missing-param.particle"),
                new Expected(LintIssue.Severity.ERROR, "LINT_INVALID_VALUE", "modules/animation.yml", "presets.bad-count.count"),
                new Expected(LintIssue.Severity.ERROR, "LINT_HEADER", "animations/bad.yml", "module"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "animations/bad.yml", "animations.dup_anim.bogus"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "animations/bad.yml", "animations.dup_anim.duration-ticks"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "animations/bad.yml", "animations.dup_anim.loop"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "animations/bad.yml", "animations.dup_anim.priority"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "animations/bad.yml", "animations.dup_anim.tracks.radius[1].tick"),
                new Expected(LintIssue.Severity.ERROR, "LINT_INVALID_VALUE", "animations/bad.yml", "animations.dup_anim.tracks.radius[1].easing"),
                new Expected(LintIssue.Severity.ERROR, "LINT_UNKNOWN_KEY", "animations/bad.yml", "animations.dup_anim.tracks.radius[2].wat"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "animations/bad.yml", "animations.dup_anim.tracks.radius[2].tick"),
                new Expected(LintIssue.Severity.ERROR, "LINT_DUPLICATE_ID", "animations/duplicate.yml", "animations.dup_anim"),
                new Expected(LintIssue.Severity.ERROR, "LINT_DUPLICATE_KEY", "animations/yaml-broken.yml", "animations.broken.loop"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "action/skills/bad.yml", "extra-top"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "action/skills/bad.yml", "skills.badfields.unknown-skill-key"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "action/skills/bad.yml", "skills.badfields.display-name"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "action/skills/bad.yml", "skills.badfields.trigger.sneak"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "action/skills/bad.yml", "skills.badfields.trigger.legacy"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "action/skills/bad.yml", "skills.badfields.cost.energy"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "action/skills/bad.yml", "skills.badfields.cost.cooldown"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "action/skills/bad.yml", "skills.badfields.cost.unknown-cost"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "action/skills/bad.yml", "skills.badfields.target.range"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "action/skills/bad.yml", "skills.badfields.target.max-targets"),
                new Expected(LintIssue.Severity.ERROR, "LINT_TYPE", "action/skills/bad.yml", "skills.badfields.target.allow-empty"),
                new Expected(LintIssue.Severity.WARNING, "LINT_INVALID_VALUE", "action/skills/bad.yml", "skills.badfields.target.center"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "action/skills/bad.yml", "skills.badfields.target.old-target"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "action/skills/bad.yml", "skills.badfields.pipeline[0].damage.bogus-param"),
                new Expected(LintIssue.Severity.WARNING, "LINT_UNKNOWN_TRIGGER", "action/skills/bad.yml", "skills.missingref.trigger"),
                new Expected(LintIssue.Severity.ERROR, "PRESET_UNKNOWN", "action/skills/bad.yml", "skills.missingref.pipeline[0].particle.preset"),
                new Expected(LintIssue.Severity.ERROR, "PRESET_PARAMETER_INVALID", "action/skills/bad.yml", "skills.missingref.pipeline[1].particle.count"),
                new Expected(LintIssue.Severity.WARNING, "LINT_INVALID_VALUE", "action/skills/bad.yml", "skills.badexpr.trigger"),
                new Expected(LintIssue.Severity.ERROR, "ACT015", "action/skills/bad.yml", "skills.badexpr.pipeline[0].require.condition"),
                new Expected(LintIssue.Severity.ERROR, "ACT015", "action/skills/bad.yml", "skills.badexpr.pipeline[1].condition.condition"),
                new Expected(LintIssue.Severity.ERROR, "ACT016", "action/skills/bad.yml", "skills.badexpr.pipeline[2].set-var.name"),
                new Expected(LintIssue.Severity.ERROR, "ACT016", "action/skills/bad.yml", "skills.badexpr.pipeline[3].set-var.name"),
                new Expected(LintIssue.Severity.ERROR, "ACT001", "action/skills/bad.yml", "skills.unknownstage.pipeline[0].unknown-stage"),
                new Expected(LintIssue.Severity.ERROR, "ACT010", "action/skills/bad.yml", "skills.expensive.pipeline[0].probability.chance"),
                new Expected(LintIssue.Severity.ERROR, "PRESET_LIMIT", "action/skills/bad.yml", "skills.limitref.pipeline[0].particle.count"),
                new Expected(LintIssue.Severity.ERROR, "LINT_DUPLICATE_ID", "action/skills/badfields.yml", ""),
                new Expected(LintIssue.Severity.ERROR, "LINT_INVALID_VALUE", "action/skills/both.yml", ""),
                new Expected(LintIssue.Severity.WARNING, "LINT_EMPTY_FILE", "action/skills/empty.yml", "skills"),
                new Expected(LintIssue.Severity.ERROR, "LINT_MISSING_FIELD", "action/skills/neither.yml", ""),
                new Expected(LintIssue.Severity.ERROR, "LINT_YAML", "action/skills/yaml-broken.yml", ""),
                new Expected(LintIssue.Severity.WARNING, "LINT_UNREFERENCED", "modules/animation.yml", "presets.orphan"),
                new Expected(LintIssue.Severity.ERROR, "LINT_HEADER", "recipes/bad.yml", "schema-version"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "recipes/bad.yml", "extra-top"),
                new Expected(LintIssue.Severity.WARNING, "LINT_IGNORED_KEY", "recipes/bad.yml", "recipes.valid.bogus"),
                new Expected(LintIssue.Severity.ERROR, "LINT_RANGE", "recipes/bad.yml", "recipes.valid.ingredients[2].amount"),
                new Expected(LintIssue.Severity.ERROR, "LINT_DUPLICATE_ID", "recipes/duplicate.yml", "recipes.valid"),
                new Expected(LintIssue.Severity.ERROR, "PACK_MCMETA_INVALID", "resourcepack/pack.mcmeta", ""),
                new Expected(LintIssue.Severity.ERROR, "ASSET_ITEM_DEFINITION_INVALID",
                        "resourcepack/assets/badns/items/bad_texture.json", "model"),
                new Expected(LintIssue.Severity.ERROR, "ASSET_MODEL_INVALID",
                        "resourcepack/assets/badns/models/item/bad_texture.json", "textures.layer0"),
                new Expected(LintIssue.Severity.ERROR, "ASSET_INVALID_PATH", "resourcepack/notes.txt", "notes.txt"),
                new Expected(LintIssue.Severity.ERROR, "TEXTURE_INVALID_PNG",
                        "resourcepack/assets/badns/textures/item/bad_texture.png", "assets/badns/textures/item/bad_texture.png"),
                new Expected(LintIssue.Severity.ERROR, "TEXTURE_NO_ALPHA",
                        "resourcepack/assets/badns/textures/item/no_alpha.png", "assets/badns/textures/item/no_alpha.png"),
                new Expected(LintIssue.Severity.WARNING, "ORPHAN_TEXTURE",
                        "resourcepack/assets/badns/textures/item/orphan.png", "assets/badns/textures/item/orphan.png"),
                new Expected(LintIssue.Severity.WARNING, "LINT_CUSTOM_ITEM_UNKNOWN",
                        "action/skills/cross.yml", "skills.unknown_item.trigger.item"),
                new Expected(LintIssue.Severity.WARNING, "LINT_CUSTOM_ITEM_MATERIAL",
                        "action/skills/cross.yml", "skills.known_item.pipeline[0].give-item.material")
        );

        List<String> missing = new java.util.ArrayList<>();
        for (Expected item : expected) {
            boolean found = report.issues().stream().anyMatch(issue ->
                    issue.severity() == item.severity()
                            && issue.code().equals(item.code())
                            && issue.file().equals(item.file())
                            && issue.path().contains(item.path()));
            if (!found) {
                missing.add(item.toString());
            }
        }
        assertTrue(missing.isEmpty(), "缺少预期诊断：" + missing);
        assertEquals(17, report.filesScanned());
        assertEquals(11, report.skillsLoaded());
        assertEquals(1, report.recipesLoaded());
        assertEquals(3, report.assetsLoaded());

        // 代表性问题核对精确行号（文件+键路径+1 起行号）。
        assertLine(report, "LINT_UNKNOWN_KEY", "octant.yml", "modules.mystery", 7);
        assertLine(report, "LINT_HEADER", "modules/script.yml", "schema-version", 1);
        assertLine(report, "LINT_RANGE", "modules/action.yml", "limits.max-stages", 4);
        assertLine(report, "ACT015", "action/skills/bad.yml", "skills.badexpr.pipeline[0].require.condition", 45);
        assertLine(report, "LINT_DUPLICATE_ID", "action/skills/badfields.yml", "", 7);
        assertLine(report, "LINT_DUPLICATE_KEY", "animations/yaml-broken.yml", "animations.broken.loop", 7);
        assertLine(report, "LINT_HEADER", "recipes/bad.yml", "schema-version", 1);
        assertLine(report, "LINT_DUPLICATE_ID", "recipes/duplicate.yml", "recipes.valid", 6);
        assertLine(report, "LINT_CUSTOM_ITEM_MATERIAL", "action/skills/cross.yml",
                "skills.known_item.pipeline[0].give-item.material", 13);
        assertLine(report, "LINT_CUSTOM_ITEM_UNKNOWN", "action/skills/cross.yml",
                "skills.unknown_item.trigger.item", 18);
        assertLine(report, "PACK_MCMETA_INVALID", "resourcepack/pack.mcmeta", "", 1);
        assertLine(report, "ASSET_INVALID_PATH", "resourcepack/notes.txt", "notes.txt", 1);
    }

    @Test
    void missingPresetSuggestionListsAvailablePresets() {
        LintReport report = TestSupport.analyzeBad().report();
        LintIssue issue = report.issues().stream()
                .filter(item -> item.code().equals("PRESET_UNKNOWN"))
                .findFirst().orElseThrow();
        assertTrue(issue.suggestion().contains("octant:frost-ring"), issue.suggestion());
        assertTrue(issue.message().contains("no-such-preset"), issue.message());
        assertEquals(LintIssue.Severity.ERROR, issue.severity());
    }

    @Test
    void invalidConfigValuesFallBackToDefaultsAndContinueLinting() {
        LoadedConfigs configs = TestSupport.analyzeBad().configs();
        assertEquals(64, configs.actionLimits().maxStages());
        assertEquals(8, configs.actionLimits().maxDepth());
        assertEquals(16, configs.actionLimits().maxTargets());
        assertEquals(20, configs.actionLimits().maxLoops());
        assertEquals(512, configs.scriptSettings().limits().maxLength());
        assertEquals(128, configs.scriptSettings().limits().maxSteps());
        assertTrue(configs.scriptSettings().whitelist().contains("combo"));
        assertEquals(configs.scriptSettings().whitelist().stream().distinct().count(),
                configs.scriptSettings().whitelist().size());
        assertFalse(configs.scriptSettings().whitelist().contains("1bad"));
        assertFalse(configs.scriptSettings().whitelist().contains("true"));
        assertEquals(8, configs.animationSettings().limits().maxTracks());
        assertEquals(16, configs.animationSettings().limits().maxParticlesPerPlay());
        assertEquals("replace", configs.animationSettings().conflictPolicy().key());
    }

    @Test
    void unreferencedPresetsAreWarningsAndStrictModeFails(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("workspace"));
        Files.delete(root.resolve("action").resolve("skills").resolve("clean.yml"));

        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(root, "workspace");
        LintReport report = analysis.report();
        assertEquals(0, report.errorCount(), () -> report.formatText(false, "test"));
        assertEquals(2, report.warningCount(), () -> report.formatText(false, "test"));
        assertTrue(report.issues().stream().allMatch(issue -> issue.code().equals("LINT_UNREFERENCED")));
        assertTrue(report.ok(false));
        assertFalse(report.ok(true));
        assertEquals(0, report.exitCode(false));
        assertEquals(1, report.exitCode(true));
        assertEquals(1, analysis.compiledSkills().size());
    }

    @Test
    void emptyDirectoryReportsLintNoFiles(@TempDir Path temp) throws IOException {
        Path empty = Files.createDirectory(temp.resolve("empty-root"));
        OfflineWorkspace.Analysis analysis = OfflineWorkspace.analyze(empty, "empty-root");
        LintReport report = analysis.report();
        assertEquals(0, report.filesScanned());
        assertEquals(1, report.errorCount());
        LintIssue issue = report.issues().get(0);
        assertEquals("LINT_NO_FILES", issue.code());
        assertEquals(LintIssue.Severity.ERROR, issue.severity());
        assertEquals(1, report.exitCode(false));
    }

    @Test
    void cleanReportTextAndJsonCarryStableContract() {
        LintReport report = TestSupport.analyzeClean().report();
        String text = report.formatText(false, "1.3.0");
        assertTrue(text.startsWith("OCTANT LINT 1.3.0 root=examples/lint/clean"), text);
        assertTrue(text.contains("files=7 skills=3 animations=2 presets=7 recipes=0 assets=0 errors=0 warnings=0"), text);
        assertTrue(text.endsWith("octant-lint: OK"), text);

        String json = report.toJson(false, "1.3.0");
        assertTrue(json.contains("\"tool\": \"octant-lint\""), json);
        assertTrue(json.contains("\"command\": \"lint\""), json);
        assertTrue(json.contains("\"errors\": 0"), json);
        assertTrue(json.contains("\"ok\": true"), json);
        assertTrue(json.contains("\"issues\": []"), json);
        assertNotNull(report.toMap(true, "1.3.0").get("root"));
    }

    private static void assertLine(LintReport report, String code, String file, String path, int line) {
        boolean found = report.issues().stream().anyMatch(issue ->
                issue.code().equals(code) && issue.file().equals(file) && issue.path().equals(path) && issue.line() == line);
        assertTrue(found, "未找到 " + code + " " + file + " " + path + ":" + line + "\n" + report.formatText(false, "test"));
    }

    private record Expected(LintIssue.Severity severity, String code, String file, String path) {
        @Override
        public String toString() {
            return severity + " " + code + " " + file + " " + path;
        }
    }
}
