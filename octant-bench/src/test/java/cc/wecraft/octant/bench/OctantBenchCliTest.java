package cc.wecraft.octant.bench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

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
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * octant-bench CLI 集成测试：帮助/版本/错误退出码、JSON 报告 schema 与全部检查点、
 * 文本报告可读性，以及含空格与中文的夹具路径。
 */
class OctantBenchCliTest {

    private static final Set<String> RESULT_NAMES = Set.of(
            "config-load", "lint", "simulate", "action-compile", "skill-pipeline",
            "animation-evaluate", "particle-resolve", "data-codec", "data-cache",
            "craft-quote", "craft-filter");

    private static Path cleanRoot() {
        return Path.of(System.getProperty("octant.examples")).resolve("lint").resolve("clean");
    }

    private record CliResult(int code, String stdout, String stderr) {
    }

    private static CliResult runCli(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(stdout, false, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(stderr, false, StandardCharsets.UTF_8);
        int code = OctantBench.run(args, out, err);
        out.flush();
        err.flush();
        return new CliResult(code, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    @Test
    void helpAndVersionExitZero() {
        CliResult help = runCli("--help");
        assertEquals(0, help.code());
        assertTrue(help.stderr().isEmpty());
        assertTrue(help.stdout().contains("octant-bench 1.4.0"));
        assertTrue(help.stdout().contains("用法："));
        for (String name : RESULT_NAMES) {
            assertTrue(help.stdout().contains(name), "帮助缺少用例 " + name);
        }
        assertTrue(help.stdout().contains("不代表真实服务端"));

        CliResult version = runCli("--version");
        assertEquals(0, version.code());
        assertEquals("octant-bench 1.4.0\n", version.stdout());
        assertTrue(version.stderr().isEmpty());
    }

    @Test
    void missingRootOrIncompleteFixtureExitsTwo(@TempDir Path temp) throws IOException {
        CliResult missing = runCli("--root", temp.resolve("nope").toString(), "--json");
        assertEquals(2, missing.code());
        assertTrue(missing.stderr().contains("根目录不存在或不是目录"));
        assertTrue(missing.stdout().isEmpty());

        Path empty = Files.createDirectories(temp.resolve("empty"));
        CliResult incomplete = runCli("--root", empty.toString(), "--json");
        assertEquals(2, incomplete.code());
        assertTrue(incomplete.stderr().contains("基准夹具不完整"));
        assertTrue(incomplete.stderr().contains("octant.yml"));
        assertTrue(incomplete.stdout().isEmpty());
    }

    @Test
    void invalidUsageExitsTwo() {
        for (String[] args : new String[][]{
                {"--rounds", "0"},
                {"--warmup=99"},
                {"--format", "yaml"},
                {"--bogus"},
                {"--root"}}) {
            CliResult result = runCli(args);
            assertEquals(2, result.code(), String.join(" ", args));
            assertTrue(result.stderr().contains("octant-bench:"), result.stderr());
            assertTrue(result.stdout().isEmpty());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void jsonReportMatchesSchemaAndAllChecks() {
        CliResult result = runCli("--root", cleanRoot().toString(), "--json", "--rounds", "2", "--warmup", "1");
        assertEquals(0, result.code(), () -> "退出码=" + result.code() + "\nstdout=" + result.stdout()
                + "\nstderr=" + result.stderr());
        assertTrue(result.stderr().isEmpty());
        Map<String, Object> report = parse(result.stdout());

        assertEquals(Set.of("schemaVersion", "tool", "version", "ok", "failures", "root", "settings",
                "environment", "results", "checks"), report.keySet());
        assertEquals(1, report.get("schemaVersion"));
        assertEquals("octant-bench", report.get("tool"));
        assertEquals("1.4.0", report.get("version"));
        assertEquals(Boolean.TRUE, report.get("ok"));
        assertEquals(List.of(), report.get("failures"));
        assertEquals(cleanRoot().toString(), report.get("root"));

        Map<String, Object> settings = (Map<String, Object>) report.get("settings");
        assertEquals(Set.of("warmupRounds", "rounds", "targetSampleMs"), settings.keySet());
        assertEquals(1, settings.get("warmupRounds"));
        assertEquals(2, settings.get("rounds"));
        assertEquals(25.0D, ((Number) settings.get("targetSampleMs")).doubleValue(), 0.0D);

        Map<String, Object> environment = (Map<String, Object>) report.get("environment");
        for (String key : List.of("osName", "osVersion", "osArch", "javaVersion", "javaVendor",
                "javaVmName", "availableProcessors", "maxMemoryBytes")) {
            assertTrue(environment.containsKey(key), "environment 缺少 " + key);
            assertNotNull(environment.get(key), key);
        }
        assertTrue(((Number) environment.get("availableProcessors")).intValue() >= 1);
        assertTrue(((Number) environment.get("maxMemoryBytes")).longValue() > 0L);

        List<Map<String, Object>> results = (List<Map<String, Object>>) report.get("results");
        assertEquals(RESULT_NAMES.size(), results.size());
        Set<String> seen = new TreeSet<>();
        for (Map<String, Object> row : results) {
            assertEquals(Set.of("name", "description", "unit", "iterations", "min", "median", "mean",
                    "p95", "max", "stddev", "opsPerSecond", "checksum", "samples"), row.keySet());
            String name = (String) row.get("name");
            assertTrue(seen.add(name), "重复用例 " + name);
            assertFalse(((String) row.get("description")).isBlank(), name);
            assertEquals("ns/op", row.get("unit"), name);
            assertTrue(((Number) row.get("iterations")).intValue() >= 1, name);
            double min = number(row, "min");
            double median = number(row, "median");
            double mean = number(row, "mean");
            double p95 = number(row, "p95");
            double max = number(row, "max");
            double stddev = number(row, "stddev");
            double ops = number(row, "opsPerSecond");
            assertTrue(min > 0.0D, name);
            assertTrue(min <= median && median <= p95 && p95 <= max, name + " 分位数顺序错误");
            assertTrue(mean >= min && mean <= max, name + " 均值越界");
            assertTrue(stddev >= 0.0D, name);
            assertTrue(ops > 0.0D, name);
            assertEquals(1_000_000_000.0D / median, ops,
                    Math.max(0.01D, ops * 1.0e-3D), name);
            assertNotNull(row.get("checksum"), name);
            List<Object> samples = (List<Object>) row.get("samples");
            assertEquals(2, samples.size(), name);
            for (Object sample : samples) {
                assertTrue(((Number) sample).doubleValue() > 0.0D, name + " 样本应为正数");
            }
        }
        assertEquals(RESULT_NAMES, seen);

        Map<String, Object> checks = (Map<String, Object>) report.get("checks");
        assertEquals(39, checks.size());
        assertEquals(4, checks.get("config.filesScanned"));
        assertEquals(2, checks.get("config.presetsDeclared"));
        assertEquals(0, checks.get("config.issues"));
        assertEquals(7, checks.get("lint.files"));
        assertEquals(3, checks.get("lint.skills"));
        assertEquals(2, checks.get("lint.animations"));
        assertEquals(7, checks.get("lint.presets"));
        assertEquals(0, checks.get("lint.errors"));
        assertEquals(0, checks.get("lint.warnings"));
        assertEquals(Boolean.TRUE, checks.get("simulate.success"));
        assertEquals(1, checks.get("simulate.hits"));
        assertEquals(6.0D, num(checks, "simulate.damage"), 0.0D);
        assertEquals(30.0D, num(checks, "simulate.energyCost"), 0.0D);
        assertEquals(60, checks.get("simulate.cooldownTicks"));
        assertEquals(13, checks.get("simulate.animationSamples"));
        assertEquals(23, checks.get("action.rootStages"));
        assertEquals(27, checks.get("action.totalStages"));
        assertEquals(23, checks.get("action.stageTypes"));
        assertEquals(Boolean.TRUE, checks.get("pipeline.success"));
        assertEquals(6.0D, num(checks, "pipeline.damage"), 0.0D);
        assertEquals(1, checks.get("pipeline.hits"));
        assertEquals(30, checks.get("pipeline.energyCost"));
        assertEquals(1.8D, num(checks, "animation.midRadius"), 0.0D);
        assertEquals(2.4D, num(checks, "animation.endRadius"), 0.0D);
        assertEquals(Boolean.TRUE, checks.get("animation.finishedAtEnd"));
        assertEquals(32, checks.get("particle.count"));
        assertEquals(2.0D, num(checks, "particle.radius"), 0.0D);
        assertEquals("RING", checks.get("particle.shape"));
        assertEquals("octant:flame-ring", checks.get("particle.presetId"));
        assertEquals(8, checks.get("dataCodec.keys"));
        assertEquals(233, checks.get("dataCodec.payloadBytes"));
        assertEquals(64, checks.get("dataCache.players"));
        assertEquals(64, checks.get("dataCache.warmFinds"));
        assertEquals(Boolean.TRUE, checks.get("dataCache.hitsOnly"));
        assertEquals(1000, checks.get("craft.recipes"));
        assertEquals(1000, checks.get("craft.visible"));
        assertEquals(12.5D, num(checks, "craft.sampleFee"), 0.0D);
        assertEquals(1000, checks.get("craftFilter.recipes"));
        assertEquals(1000, checks.get("craftFilter.visible"));
    }

    @Test
    void textReportListsEveryMetricAndStatus() {
        CliResult result = runCli("--text", "--root", cleanRoot().toString(), "--rounds", "2", "--warmup", "1");
        assertEquals(0, result.code(), result.stderr());
        assertTrue(result.stderr().isEmpty());
        String text = result.stdout();
        assertTrue(text.startsWith("octant-bench 1.4.0\nstatus: OK\n"), text);
        assertTrue(text.contains("warmupRounds=1, rounds=2, targetSampleMs=25"));
        assertTrue(text.contains("checks:"));
        assertTrue(text.contains("dataCodec.payloadBytes=233"));
        assertFalse(text.contains("failures:"));
        for (String name : RESULT_NAMES) {
            assertTrue(text.contains("[" + name + "]"), "文本报告缺少 " + name);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void fixtureCopyWithSpacesAndChinesePathIsAccepted(@TempDir Path temp) throws IOException {
        Path source = cleanRoot();
        Path target = temp.resolve("夹具 空格 clean");
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination);
                }
            }
        }
        CliResult result = runCli("--root", target.toString(), "--json", "--rounds", "1", "--warmup", "0");
        assertEquals(0, result.code(), result.stderr());
        Map<String, Object> report = parse(result.stdout());
        assertEquals(Boolean.TRUE, report.get("ok"));
        Map<String, Object> checks = (Map<String, Object>) report.get("checks");
        assertEquals(27, checks.get("action.totalStages"));
        assertEquals(7, checks.get("lint.files"));
    }

    private static Map<String, Object> parse(String json) {
        Object loaded = new Yaml().load(json);
        assertTrue(loaded instanceof Map<?, ?>, "报告应为 JSON 对象");
        return (Map<String, Object>) loaded;
    }

    private static double number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        assertTrue(value instanceof Number, key + " 应为数字，实际 " + value);
        return ((Number) value).doubleValue();
    }

    private static double num(Map<String, Object> checks, String key) {
        Object value = checks.get(key);
        assertTrue(value instanceof Number, key + " 应为数字，实际 " + value);
        return ((Number) value).doubleValue();
    }
}
