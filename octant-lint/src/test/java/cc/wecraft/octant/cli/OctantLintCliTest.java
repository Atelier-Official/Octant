package cc.wecraft.octant.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OctantLintCliTest {

    @Test
    void helpVersionAndUsageErrors() {
        CliRun help = cli("help");
        assertEquals(0, help.code());
        assertTrue(help.out().contains("octant-lint 1.4.0"), help.out());
        assertTrue(help.out().contains("lint"), help.out());
        assertTrue(help.out().contains("simulate"), help.out());

        CliRun version = cli("--version");
        assertEquals(0, version.code());
        assertEquals("octant-lint 1.4.0", version.out().trim());

        CliRun noArgs = cli();
        assertEquals(2, noArgs.code());
        assertTrue(noArgs.err().contains("用法"), noArgs.err());

        CliRun unknown = cli("frobnicate");
        assertEquals(2, unknown.code());
        assertTrue(unknown.err().contains("未知子命令"), unknown.err());

        CliRun lintHelp = cli("lint", "--help");
        assertEquals(0, lintHelp.code());
        assertTrue(lintHelp.out().contains("octant-lint lint"), lintHelp.out());
        assertTrue(lintHelp.out().contains("--strict"), lintHelp.out());

        CliRun simulateHelp = cli("simulate", "--help");
        assertEquals(0, simulateHelp.code());
        assertTrue(simulateHelp.out().contains("octant-lint simulate"), simulateHelp.out());
        assertTrue(simulateHelp.out().contains("--skill"), simulateHelp.out());

        assertEquals(2, cli("lint", "--unknown").code());
        CliRun badFormat = cli("lint", "--format", "xml");
        assertEquals(2, badFormat.code());
        assertTrue(badFormat.err().contains("--format"), badFormat.err());
        assertEquals(2, cli("lint", "--root").code());
        assertEquals(2, cli("simulate", "--root", TestSupport.cleanRoot().toString()).code());
        assertTrue(cli("simulate", "--skill", "x", "--targets", "abc").err().contains("--targets"));
        assertTrue(cli("simulate", "--skill", "x", "--permission", "maybe").err().contains("--permission"));
        assertTrue(cli("simulate", "--skill", "x", "--var", "bad").err().contains("--var"));
    }

    @Test
    void lintCleanTextAndJsonContract() {
        String root = TestSupport.cleanRoot().toString();
        CliRun text = cli("lint", root);
        assertEquals(0, text.code(), text.err());
        assertTrue(text.out().contains("OCTANT LINT 1.4.0 root=" + root), text.out());
        assertTrue(text.out().contains("files=7 skills=3 animations=2 presets=7 recipes=0 assets=0 errors=0 warnings=0"), text.out());
        assertTrue(text.out().contains("octant-lint: OK"), text.out());

        CliRun jsonRun = cli("lint", "--json", root);
        assertEquals(0, jsonRun.code(), jsonRun.err());
        Map<String, Object> json = parseJson(jsonRun.out());
        assertEquals(Set.of("tool", "version", "command", "root", "strict", "files", "skills", "animations",
                "presets", "recipes", "assets", "errors", "warnings", "ok", "issues"), json.keySet());
        assertEquals("octant-lint", json.get("tool"));
        assertEquals("1.4.0", json.get("version"));
        assertEquals("lint", json.get("command"));
        assertEquals(root, json.get("root"));
        assertEquals(Boolean.FALSE, json.get("strict"));
        assertEquals(7, json.get("files"));
        assertEquals(3, json.get("skills"));
        assertEquals(2, json.get("animations"));
        assertEquals(7, json.get("presets"));
        assertEquals(0, json.get("recipes"));
        assertEquals(0, json.get("assets"));
        assertEquals(0, json.get("errors"));
        assertEquals(0, json.get("warnings"));
        assertEquals(Boolean.TRUE, json.get("ok"));
        assertEquals(List.of(), json.get("issues"));

        CliRun strictJson = cli("lint", "--strict", "--format", "json", root);
        assertEquals(0, strictJson.code());
        Map<String, Object> strict = parseJson(strictJson.out());
        assertEquals(Boolean.TRUE, strict.get("strict"));
        assertEquals(Boolean.TRUE, strict.get("ok"));
    }

    @Test
    void lintBadFixtureFailsWithDiagnosticsInBothFormats() {
        String root = TestSupport.badRoot().toString();
        CliRun text = cli("lint", root);
        assertEquals(1, text.code());
        assertTrue(text.out().contains("[ERROR] ACT015 action/skills/bad.yml:45 skills.badexpr.pipeline[0].require.condition: "),
                text.out());
        assertTrue(text.out().contains("[WARNING] LINT_UNREFERENCED modules/animation.yml:44 presets.orphan: ")
                        || text.out().contains("[WARNING] LINT_UNREFERENCED modules/animation.yml:"),
                text.out());
        assertTrue(text.out().contains("octant-lint: FAILED ("), text.out());

        CliRun jsonRun = cli("lint", "--json", root);
        assertEquals(1, jsonRun.code());
        Map<String, Object> json = parseJson(jsonRun.out());
        assertEquals(Boolean.FALSE, json.get("ok"));
        int errors = (Integer) json.get("errors");
        int warnings = (Integer) json.get("warnings");
        assertTrue(errors >= 50, "errors=" + errors);
        assertTrue(warnings >= 15, "warnings=" + warnings);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> issues = (List<Map<String, Object>>) json.get("issues");
        assertEquals(errors + warnings, issues.size());
        boolean foundAct015 = false;
        for (Map<String, Object> issue : issues) {
            assertEquals(Set.of("severity", "code", "file", "path", "line", "message", "suggestion"), issue.keySet());
            assertInstanceOf(Integer.class, issue.get("line"));
            assertTrue(((Integer) issue.get("line")) > 0, issue.toString());
            if ("ACT015".equals(issue.get("code"))
                    && "action/skills/bad.yml".equals(issue.get("file"))
                    && "skills.badexpr.pipeline[0].require.condition".equals(issue.get("path"))) {
                foundAct015 = true;
                assertEquals(45, issue.get("line"));
                assertTrue(((String) issue.get("message")).contains("SCRIPT_UNKNOWN_VARIABLE"), issue.toString());
                assertFalse(((String) issue.get("suggestion")).isBlank(), issue.toString());
            }
        }
        assertTrue(foundAct015, "JSON issues 缺少 ACT015 诊断");
    }

    @Test
    void lintWarningOnlyDefaultPassesAndStrictFails(@TempDir Path temp) throws IOException {
        Path root = TestSupport.copyClean(temp.resolve("workspace"));
        Files.delete(root.resolve("action").resolve("skills").resolve("clean.yml"));

        CliRun normal = cli("lint", root.toString());
        assertEquals(0, normal.code(), normal.out());
        assertTrue(normal.out().contains("errors=0 warnings=2"), normal.out());
        assertTrue(normal.out().contains("octant-lint: OK (2 warning(s), use --strict to fail on warnings)"), normal.out());

        CliRun strict = cli("lint", "--strict", "--json", root.toString());
        assertEquals(1, strict.code(), strict.out());
        Map<String, Object> json = parseJson(strict.out());
        assertEquals(Boolean.FALSE, json.get("ok"));
        assertEquals(0, json.get("errors"));
        assertEquals(2, json.get("warnings"));
        assertEquals(Boolean.TRUE, json.get("strict"));
    }

    @Test
    void lintMissingRootAndEmptyDirectoryExitCodes(@TempDir Path temp) throws IOException {
        Path missing = temp.resolve("does-not-exist");
        CliRun missingRun = cli("lint", missing.toString());
        assertEquals(2, missingRun.code());
        assertTrue(missingRun.err().contains("根目录不存在"), missingRun.err());

        Path empty = Files.createDirectory(temp.resolve("empty"));
        CliRun emptyRun = cli("lint", "--json", empty.toString());
        assertEquals(1, emptyRun.code(), emptyRun.out());
        Map<String, Object> json = parseJson(emptyRun.out());
        assertEquals(0, json.get("files"));
        assertEquals(1, json.get("errors"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> issues = (List<Map<String, Object>>) json.get("issues");
        assertEquals("LINT_NO_FILES", issues.get(0).get("code"));
        assertEquals("ERROR", issues.get(0).get("severity"));
        assertEquals(0, issues.get(0).get("line"));
    }

    @Test
    void simulateEmberTextAndJsonContract() {
        String root = TestSupport.cleanRoot().toString();
        CliRun text = cli("simulate", "--root", root, "--skill", "clean/ember");
        assertEquals(0, text.code(), text.err());
        assertTrue(text.out().startsWith("OCTANT SIMULATE clean/ember"), text.out());
        assertTrue(text.out().contains("result: SUCCESS failure=NONE"), text.out());
        assertTrue(text.out().contains("cost: energy=15 remaining=85 cooldownTicks=40 cooldownSet=true"), text.out());
        assertTrue(text.out().contains("effect: hits=1 damage=4 heal=0 truncated=false"), text.out());
        assertTrue(text.out().contains("targets: target-1=16/20"), text.out());
        assertTrue(text.out().contains("events=particle(preset=octant:frost-ring, shape=ring, particle=snowflake, count=24, centers=1)"), text.out());

        CliRun jsonRun = cli("simulate", "--root", root, "--skill", "clean/ember", "--json");
        assertEquals(0, jsonRun.code(), jsonRun.err());
        Map<String, Object> json = parseJson(jsonRun.out());
        assertEquals(Set.of("tool", "version", "command", "skill", "success", "failure", "message", "hits",
                "energyCost", "cooldownTicks", "cooldownSet", "energy", "damageDealt", "healDone", "caster",
                "targets", "timeline", "trace", "truncated"), json.keySet());
        assertEquals("octant-lint", json.get("tool"));
        assertEquals("1.4.0", json.get("version"));
        assertEquals("simulate", json.get("command"));
        assertEquals("clean/ember", json.get("skill"));
        assertEquals(Boolean.TRUE, json.get("success"));
        assertEquals("NONE", json.get("failure"));
        assertEquals("", json.get("message"));
        assertEquals(1, json.get("hits"));
        assertEquals(15, json.get("energyCost"));
        assertEquals(40, json.get("cooldownTicks"));
        assertEquals(Boolean.TRUE, json.get("cooldownSet"));
        assertEquals(Map.of("initial", 100, "cost", 15, "remaining", 85), json.get("energy"));
        assertEquals(4, json.get("damageDealt"));
        assertEquals(0, json.get("healDone"));
        assertEquals(Map.of("health", 20, "maxHealth", 20), json.get("caster"));
        assertEquals(Boolean.FALSE, json.get("truncated"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> targets = (List<Map<String, Object>>) json.get("targets");
        assertEquals(1, targets.size());
        assertEquals(Map.of("id", "target-1", "health", 16, "maxHealth", 20, "alive", true), targets.get(0));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> timeline = (List<Map<String, Object>>) json.get("timeline");
        assertEquals(1, timeline.size());
        assertEquals(0, timeline.get(0).get("tick"));
        assertEquals(85, timeline.get(0).get("energy"));
        assertEquals(20, timeline.get(0).get("casterHealth"));
        assertEquals(Map.of(), timeline.get(0).get("vars"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> events = (List<Map<String, Object>>) timeline.get(0).get("events");
        assertEquals(List.of("particle", "damage", "message"),
                events.stream().map(event -> event.get("type")).toList());
        assertEquals("余烬命中 ZOMBIE", events.get(2).get("text"));

        CliRun shortName = cli("simulate", "--root", root, "--skill", "aegis", "--json");
        assertEquals(0, shortName.code(), shortName.err());
        assertEquals("clean/aegis", parseJson(shortName.out()).get("skill"));
    }

    @Test
    void simulateStormTimelineAndAnimationJson(@TempDir Path temp) throws IOException {
        String root = TestSupport.cleanRoot().toString();
        CliRun run = cli("simulate", "--root", root, "--skill", "clean/storm", "--targets", "2",
                "--seed", "0", "--animation", "ember_cast", "--animation-step", "6", "--json");
        assertEquals(0, run.code(), run.err());
        Map<String, Object> json = parseJson(run.out());
        assertEquals(Boolean.TRUE, json.get("success"));
        assertEquals(2, json.get("hits"));
        assertEquals(30, json.get("energyCost"));
        assertEquals(12, json.get("damageDealt"));
        assertEquals(Map.of("initial", 100, "cost", 30, "remaining", 70), json.get("energy"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> timeline = (List<Map<String, Object>>) json.get("timeline");
        assertEquals(List.of(0, 10, 15), timeline.stream().map(sample -> sample.get("tick")).toList());
        assertEquals(Map.of("combo", 31), timeline.get(0).get("vars"));
        @SuppressWarnings("unchecked")
        Map<String, Object> animations = (Map<String, Object>) json.get("animations");
        assertEquals(Set.of("octant:ember_cast"), animations.keySet());
        @SuppressWarnings("unchecked")
        Map<String, Object> cast = (Map<String, Object>) animations.get("octant:ember_cast");
        assertEquals(24, cast.get("durationTicks"));
        assertEquals(Boolean.FALSE, cast.get("loop"));
        assertEquals(10, cast.get("priority"));
        assertEquals(6, cast.get("step"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> samples = (List<Map<String, Object>>) cast.get("samples");
        assertEquals(List.of(0, 6, 12, 18, 24), samples.stream().map(sample -> sample.get("tick")).toList());
        assertEquals(Map.of("radius", 2.4, "glow", 1), samples.get(4).get("values"));

        // CLI --var 自动解析布尔/数字/字符串，并在表达式中可见。
        Path custom = TestSupport.copyClean(temp.resolve("vars-root"));
        Path scriptFile = custom.resolve("modules").resolve("script.yml");
        String scriptText = Files.readString(scriptFile).replace("\r\n", "\n");
        Files.writeString(scriptFile, scriptText.replace("    - combo\n", "    - combo\n    - flag\n"));
        Files.writeString(custom.resolve("action").resolve("skills").resolve("vars.yml"), """
                schema-version: 1
                module: action
                namespace: cli
                trigger: sneak
                target:
                  type: self
                pipeline:
                  - condition:
                      condition: "combo == 2 && flag == true && world == 'world'"
                      then:
                        - message:
                            text: "vars ok {combo}"
                      else:
                        - message:
                            text: "vars bad"
                """);
        CliRun varsRun = cli("simulate", "--root", custom.toString(), "--skill", "cli/vars",
                "--var", "combo=2", "--var", "flag=true", "--json");
        assertEquals(0, varsRun.code(), varsRun.err());
        Map<String, Object> varsJson = parseJson(varsRun.out());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> varsTimeline = (List<Map<String, Object>>) varsJson.get("timeline");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> varsEvents = (List<Map<String, Object>>) varsTimeline.get(0).get("events");
        Map<String, Object> message = varsEvents.stream().filter(e -> "message".equals(e.get("type"))).findFirst().orElseThrow();
        assertEquals("vars ok 2", message.get("text"));
    }

    @Test
    void simulateBusinessFailuresAndFatalUsageErrors() {
        String root = TestSupport.cleanRoot().toString();

        assertBusinessFailure(root, List.of("--permission", "false"), "PERMISSION");
        assertBusinessFailure(root, List.of("--energy", "10"), "ENERGY");
        assertBusinessFailure(root, List.of("--cooldown-remaining", "5"), "COOLDOWN");

        CliRun stormRequirement = cli("simulate", "--root", root, "--skill", "clean/storm",
                "--targets", "1", "--energy", "10", "--json");
        assertEquals(1, stormRequirement.code(), stormRequirement.err());
        Map<String, Object> requirement = parseJson(stormRequirement.out());
        assertEquals(Boolean.FALSE, requirement.get("success"));
        assertEquals("REQUIREMENT_NOT_MET", requirement.get("failure"));
        assertEquals("能量或目标不足", requirement.get("message"));
        assertEquals(Map.of("initial", 10, "cost", 0, "remaining", 10), requirement.get("energy"));
        assertEquals(0, requirement.get("hits"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> timeline = (List<Map<String, Object>>) requirement.get("timeline");
        assertEquals(1, timeline.size());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> events = (List<Map<String, Object>>) timeline.get(0).get("events");
        assertEquals("fail", events.get(0).get("type"));
        assertEquals("REQUIREMENT_NOT_MET", events.get(0).get("failure"));
        assertTrue(((List<?>) requirement.get("trace")).contains("require blocked: energy >= 20 && target_exists"));

        CliRun stormTarget = cli("simulate", "--root", root, "--skill", "clean/storm",
                "--targets", "0", "--energy", "100", "--json");
        assertEquals(1, stormTarget.code());
        assertEquals("TARGET_MISSING", parseJson(stormTarget.out()).get("failure"));

        CliRun tooManyTargets = cli("simulate", "--root", root, "--skill", "clean/ember", "--targets", "300");
        assertEquals(2, tooManyTargets.code());
        assertTrue(tooManyTargets.err().contains("模拟参数非法"), tooManyTargets.err());

        CliRun unknownSkill = cli("simulate", "--root", root, "--skill", "clean/nope");
        assertEquals(2, unknownSkill.code());
        assertTrue(unknownSkill.err().contains("未找到技能"), unknownSkill.err());
        assertTrue(unknownSkill.err().contains("clean/ember"), unknownSkill.err());

        CliRun shortAmbiguousOrUnknown = cli("simulate", "--root", TestSupport.badRoot().toString(), "--skill", "badexpr");
        assertEquals(2, shortAmbiguousOrUnknown.code());
        assertTrue(shortAmbiguousOrUnknown.err().contains("未通过离线编译"), shortAmbiguousOrUnknown.err());
        assertTrue(shortAmbiguousOrUnknown.err().contains("ACT015"), shortAmbiguousOrUnknown.err());

        CliRun unknownAnimation = cli("simulate", "--root", root, "--skill", "clean/ember", "--animation", "nope");
        assertEquals(2, unknownAnimation.code());
        assertTrue(unknownAnimation.err().contains("未知时间线"), unknownAnimation.err());

        CliRun energyVar = cli("simulate", "--root", root, "--skill", "clean/ember", "--var", "energy=5");
        assertEquals(2, energyVar.code());
        assertTrue(energyVar.err().contains("energy"), energyVar.err());

        CliRun missingRoot = cli("simulate", "--root", root + "-missing", "--skill", "clean/ember");
        assertEquals(2, missingRoot.code());
        assertTrue(missingRoot.err().contains("根目录不存在"), missingRoot.err());
    }

    @Test
    void simulateTextOutputShowsTraceAndAnimationSamples() {
        CliRun run = cli("simulate", "--root", TestSupport.cleanRoot().toString(), "--skill", "clean/ember",
                "--animation", "ember_cast", "--animation-step", "12");
        assertEquals(0, run.code(), run.err());
        String out = run.out();
        assertTrue(out.contains("trace:\n"), out);
        assertTrue(out.contains("stage#1 particle"), out);
        assertTrue(out.contains("animation octant:ember_cast duration=24 loop=false step=12"), out);
        assertTrue(out.contains("tick 12 {radius=1.8, glow=0.25}"), out);
        assertTrue(out.contains("tick 24 {radius=2.4, glow=1}"), out);
    }

    private static void assertBusinessFailure(String root, List<String> extra, String expectedFailure) {
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        list.add("simulate");
        list.add("--root");
        list.add(root);
        list.add("--skill");
        list.add("clean/ember");
        list.addAll(extra);
        list.add("--json");
        CliRun run = cli(list.toArray(String[]::new));
        assertEquals(1, run.code(), run.err());
        Map<String, Object> json = parseJson(run.out());
        assertEquals(Boolean.FALSE, json.get("success"));
        assertEquals(expectedFailure, json.get("failure"));
        assertEquals(0, json.get("hits"));
        assertEquals(0, json.get("energyCost"));
        assertEquals(Boolean.FALSE, json.get("cooldownSet"));
        assertEquals(0, json.get("damageDealt"));
        assertEquals(0, json.get("healDone"));
        assertEquals(1, ((List<?>) json.get("timeline")).size());
        assertEquals(40, json.get("cooldownTicks"));
        assertNotNull(run.out());
    }

    private record CliRun(int code, String out, String err) {
    }

    private static CliRun cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code;
        try (PrintStream outStream = new PrintStream(out, true, StandardCharsets.UTF_8);
             PrintStream errStream = new PrintStream(err, true, StandardCharsets.UTF_8)) {
            code = OctantLint.run(args, outStream, errStream);
        }
        return new CliRun(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> parseJson(String text) {
        Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        assertInstanceOf(Map.class, loaded, "输出不是 JSON 对象：" + text);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) loaded;
        return map;
    }

    @SuppressWarnings("unused")
    private static Set<String> sorted(Iterable<String> values) {
        TreeSet<String> set = new TreeSet<>();
        values.forEach(set::add);
        return set;
    }
}
