package cc.wecraft.octant.bench;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 基准 harness 单测：用例夹具检查点、参数解析、执行器统计与失败路径
 * （NaN 检查值、校验和不稳定、setup 异常）。
 */
class BenchHarnessTest {

    private static Path cleanRoot() {
        return Path.of(System.getProperty("octant.examples")).resolve("lint").resolve("clean");
    }

    @Test
    void allCasesExposeStableChecksAndDeterministicChecksums() {
        List<BenchCase> cases = BenchCases.all();
        List<String> names = cases.stream().map(BenchCase::name).toList();
        assertEquals(List.of(
                "config-load", "lint", "simulate", "action-compile", "skill-pipeline",
                "animation-evaluate", "particle-resolve", "data-codec", "data-cache",
                "craft-quote", "craft-filter"), names);
        assertEquals(11, names.stream().distinct().count());

        Map<String, Object> merged = new LinkedHashMap<>();
        Path root = cleanRoot();
        for (BenchCase benchCase : cases) {
            BenchCase.Workload workload = benchCase.setup(root);
            Map<String, Object> checks = workload.checks();
            assertFalse(checks.isEmpty(), benchCase.name());
            for (Map.Entry<String, Object> entry : checks.entrySet()) {
                assertFalse(merged.containsKey(entry.getKey()), "重复检查键 " + entry.getKey());
                merged.put(entry.getKey(), entry.getValue());
            }
            long first = workload.run(1);
            long second = workload.run(1);
            assertEquals(first, second, benchCase.name() + " 单次执行校验和应可重复");
            assertEquals(first, workload.run(7), benchCase.name() + " 校验和不得随批大小变化");
        }

        assertEquals(39, merged.size());
        assertEquals(4, merged.get("config.filesScanned"));
        assertEquals(2, merged.get("config.presetsDeclared"));
        assertEquals(7, merged.get("lint.files"));
        assertEquals(3, merged.get("lint.skills"));
        assertEquals(2, merged.get("lint.animations"));
        assertEquals(7, merged.get("lint.presets"));
        assertEquals(13, merged.get("simulate.animationSamples"));
        assertEquals(23, merged.get("action.rootStages"));
        assertEquals(27, merged.get("action.totalStages"));
        assertEquals(23, merged.get("action.stageTypes"));
        assertEquals(6.0D, ((Number) merged.get("pipeline.damage")).doubleValue(), 0.0D);
        assertEquals(30, ((Number) merged.get("pipeline.energyCost")).intValue());
        assertEquals(1.8D, ((Number) merged.get("animation.midRadius")).doubleValue(), 0.0D);
        assertEquals(2.4D, ((Number) merged.get("animation.endRadius")).doubleValue(), 0.0D);
        assertEquals(Boolean.TRUE, merged.get("animation.finishedAtEnd"));
        assertEquals("RING", merged.get("particle.shape"));
        assertEquals("octant:flame-ring", merged.get("particle.presetId"));
        assertEquals(233, merged.get("dataCodec.payloadBytes"));
        assertEquals(64, merged.get("dataCache.warmFinds"));
        assertEquals(Boolean.TRUE, merged.get("dataCache.hitsOnly"));
        assertEquals(1000, merged.get("craft.visible"));
        assertEquals(12.5D, ((Number) merged.get("craft.sampleFee")).doubleValue(), 0.0D);
        assertEquals(1000, merged.get("craftFilter.visible"));
    }

    @Test
    void optionsDefaultsAndBothRootFormsParse() throws Exception {
        BenchOptions defaults = BenchOptions.parse(new String[0]);
        assertEquals(Path.of(OctantBench.DEFAULT_ROOT), defaults.root());
        assertEquals(7, defaults.rounds());
        assertEquals(2, defaults.warmupRounds());
        assertFalse(defaults.json());
        assertFalse(defaults.help());

        BenchOptions inline = BenchOptions.parse(new String[]{
                "--root=some/clean", "--json", "--rounds=3", "--warmup", "1"});
        assertEquals(Path.of("some/clean"), inline.root());
        assertTrue(inline.json());
        assertEquals(3, inline.rounds());
        assertEquals(1, inline.warmupRounds());

        BenchOptions positional = BenchOptions.parse(new String[]{"path with space", "--format", "text"});
        assertEquals(Path.of("path with space"), positional.root());
        assertFalse(positional.json());
    }

    @Test
    void optionsRejectInvalidAndConflictingArguments() {
        assertUsage(() -> BenchOptions.parse(new String[]{"--rounds", "0"}), "rounds");
        assertUsage(() -> BenchOptions.parse(new String[]{"--rounds=51"}), "rounds");
        assertUsage(() -> BenchOptions.parse(new String[]{"--warmup=-1"}), "warmup");
        assertUsage(() -> BenchOptions.parse(new String[]{"--warmup", "abc"}), "整数");
        assertUsage(() -> BenchOptions.parse(new String[]{"--format", "yaml"}), "format");
        assertUsage(() -> BenchOptions.parse(new String[]{"--root"}), "缺少参数值");
        assertUsage(() -> BenchOptions.parse(new String[]{"--root", "a", "b"}), "重复指定");
        assertUsage(() -> BenchOptions.parse(new String[]{"--unknown"}), "未知选项");
    }

    @Test
    void harnessRunsCalibrationWarmupAndSamplingWithDeterministicChecksum() {
        int[] totalOps = {0};
        int[] calls = {0};
        BenchCase fake = new SimpleCase("fake-case", "假用例", checks -> new BenchCase.Workload() {
            @Override
            public Map<String, Object> checks() {
                return checks;
            }

            @Override
            public long run(int iterations) {
                calls[0]++;
                totalOps[0] += iterations;
                return iterations;
            }
        });
        BenchOptions options = new BenchOptions(cleanRoot(), true, 4, 2, false, false);
        BenchReport report = BenchHarness.run(cleanRoot(), options, List.of(fake), "test");
        assertTrue(report.ok(), report.failures().toString());
        assertEquals(1, report.results().size());
        BenchReport.Result result = report.results().get(0);
        assertEquals("ns/op", result.unit());
        assertTrue(result.iterations() >= 1);
        assertEquals(4, result.samples().size());
        assertEquals(result.iterations(), result.checksum());
        assertTrue(result.min() <= result.median());
        assertTrue(result.median() <= result.p95());
        assertTrue(result.p95() <= result.max());
        assertTrue(result.mean() >= result.min() && result.mean() <= result.max());
        assertEquals(1_000_000_000.0D / result.median(), result.opsPerSecond(), 1.0e-6);
        // 校准至少 1 次 + 2 轮预热 + 4 轮采样。
        assertTrue(calls[0] >= 7, "calls=" + calls[0]);
        assertTrue(totalOps[0] >= result.iterations() * 6);
        assertEquals(Boolean.TRUE, report.checks().get("check.fake-case"));
        Map<String, Object> json = parseJson(report.toJson());
        assertEquals(1, json.get("schemaVersion"));
        assertEquals("octant-bench", json.get("tool"));
        assertEquals(Boolean.TRUE, json.get("ok"));
        assertTrue(report.toJson().contains("\"warmupRounds\": 2"));
        assertTrue(report.formatText().contains("status: OK"));
        assertTrue(report.formatText().contains("[fake-case]"));
    }

    @Test
    void harnessRecordsSetupFailureAndContinuesWithOtherCases() {
        BenchCase broken = new SimpleCase("broken", "准备失败用例", checks -> {
            throw new IllegalStateException("boom-setup");
        });
        BenchCase healthy = new SimpleCase("healthy", "正常用例", checks -> new BenchCase.Workload() {
            @Override
            public Map<String, Object> checks() {
                return checks;
            }

            @Override
            public long run(int iterations) {
                return iterations;
            }
        });
        BenchOptions options = new BenchOptions(cleanRoot(), true, 2, 1, false, false);
        BenchReport report = BenchHarness.run(cleanRoot(), options, List.of(broken, healthy), "test");
        assertFalse(report.ok());
        assertEquals(1, report.results().size(), report.failures().toString());
        assertEquals("healthy", report.results().get(0).name());
        assertTrue(report.failures().stream().anyMatch(text -> text.startsWith("broken:")
                && text.contains("boom-setup")), report.failures().toString());
        String json = report.toJson();
        assertTrue(json.contains("\"ok\": false"));
        assertTrue(json.contains("boom-setup"));
        assertFalse(report.formatText().contains("status: OK"));
        assertTrue(report.formatText().contains("failures:"));
    }

    @Test
    void harnessRejectsNonFiniteCheckValues() {
        Map<String, Object> badChecks = new LinkedHashMap<>();
        badChecks.put("bad.value", Double.NaN);
        BenchCase bad = new SimpleCase("bad-check", "NaN 检查值", checks -> new BenchCase.Workload() {
            @Override
            public Map<String, Object> checks() {
                return badChecks;
            }

            @Override
            public long run(int iterations) {
                return iterations;
            }
        });
        BenchOptions options = new BenchOptions(cleanRoot(), true, 1, 0, false, false);
        BenchReport report = BenchHarness.run(cleanRoot(), options, List.of(bad), "test");
        assertFalse(report.ok());
        assertTrue(report.failures().stream().anyMatch(text -> text.contains("有限数字")),
                report.failures().toString());
        assertTrue(report.checks().isEmpty());
    }

    @Test
    void harnessDetectsUnstableChecksumAcrossRounds() {
        BenchCase unstable = new SimpleCase("unstable", "校验和漂移", checks -> new BenchCase.Workload() {
            private long counter;

            @Override
            public Map<String, Object> checks() {
                return checks;
            }

            @Override
            public long run(int iterations) {
                return ++counter;
            }
        });
        BenchOptions options = new BenchOptions(cleanRoot(), true, 2, 1, false, false);
        BenchReport report = BenchHarness.run(cleanRoot(), options, List.of(unstable), "test");
        assertFalse(report.ok());
        assertTrue(report.failures().stream().anyMatch(text -> text.contains("校验和不稳定")),
                report.failures().toString());
        assertTrue(report.results().isEmpty());
    }

    @Test
    void harnessRejectsDuplicateCheckKeysAcrossCases() {
        Map<String, Object> duplicate = Map.of("shared.key", 1);
        BenchCase first = new SimpleCase("first", "第一个", checks -> new BenchCase.Workload() {
            @Override
            public Map<String, Object> checks() {
                return duplicate;
            }

            @Override
            public long run(int iterations) {
                return iterations;
            }
        });
        BenchCase second = new SimpleCase("second", "第二个", checks -> new BenchCase.Workload() {
            @Override
            public Map<String, Object> checks() {
                return duplicate;
            }

            @Override
            public long run(int iterations) {
                return iterations;
            }
        });
        BenchOptions options = new BenchOptions(cleanRoot(), true, 1, 0, false, false);
        BenchReport report = BenchHarness.run(cleanRoot(), options, List.of(first, second), "test");
        assertFalse(report.ok());
        assertEquals(1, report.results().size());
        assertTrue(report.failures().stream().anyMatch(text -> text.contains("duplicate check key")),
                report.failures().toString());
    }

    // ---------------------------------------------------------------- 辅助

    @FunctionalInterface
    private interface WorkloadFactory {
        BenchCase.Workload create(Map<String, Object> checks);
    }

    private record SimpleCase(String name, String description, WorkloadFactory factory) implements BenchCase {
        @Override
        public Workload setup(Path root) {
            return factory.create(Map.of("check." + name, true));
        }
    }

    private static void assertUsage(ThrowingCall call, String expectedFragment) {
        BenchOptions.UsageException error = assertThrows(BenchOptions.UsageException.class, call::run);
        assertTrue(error.getMessage().contains(expectedFragment),
                "expected fragment " + expectedFragment + " in " + error.getMessage());
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run() throws Exception;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJson(String text) {
        Object loaded = new org.yaml.snakeyaml.Yaml().load(text);
        assertTrue(loaded instanceof Map<?, ?>, "JSON 顶层应为对象");
        return (Map<String, Object>) loaded;
    }
}
