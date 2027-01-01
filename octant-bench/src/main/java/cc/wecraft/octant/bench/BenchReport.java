package cc.wecraft.octant.bench;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 基准报告：固定 schema、环境快照、每用例统计与语义检查点；支持 JSON 与文本输出。
 */
final class BenchReport {

    static final int SCHEMA_VERSION = 1;
    static final String TOOL = "octant-bench";

    record Result(
            String name,
            String description,
            String unit,
            int iterations,
            double min,
            double median,
            double mean,
            double p95,
            double max,
            double stddev,
            double opsPerSecond,
            long checksum,
            List<Double> samples
    ) {
    }

    private final String version;
    private final String root;
    private final int warmupRounds;
    private final int rounds;
    private final double targetSampleMs;
    private final Map<String, Object> environment;
    private final List<Result> results;
    private final Map<String, Object> checks;
    private final List<String> failures;

    BenchReport(
            String version,
            String root,
            int warmupRounds,
            int rounds,
            double targetSampleMs,
            Map<String, Object> environment,
            List<Result> results,
            Map<String, Object> checks,
            List<String> failures) {
        this.version = version;
        this.root = root;
        this.warmupRounds = warmupRounds;
        this.rounds = rounds;
        this.targetSampleMs = targetSampleMs;
        this.environment = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(environment));
        this.results = List.copyOf(results);
        this.checks = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(checks));
        this.failures = List.copyOf(failures);
    }

    boolean ok() {
        return failures.isEmpty() && results.size() > 0;
    }

    List<Result> results() {
        return results;
    }

    Map<String, Object> checks() {
        return checks;
    }

    List<String> failures() {
        return failures;
    }

    String toJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", SCHEMA_VERSION);
        root.put("tool", TOOL);
        root.put("version", version);
        root.put("ok", ok());
        root.put("failures", failures);
        root.put("root", this.root);
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("warmupRounds", warmupRounds);
        settings.put("rounds", rounds);
        settings.put("targetSampleMs", targetSampleMs);
        root.put("settings", settings);
        root.put("environment", environment);
        List<Object> rows = new ArrayList<>();
        for (Result result : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", result.name());
            row.put("description", result.description());
            row.put("unit", result.unit());
            row.put("iterations", result.iterations());
            row.put("min", result.min());
            row.put("median", result.median());
            row.put("mean", result.mean());
            row.put("p95", result.p95());
            row.put("max", result.max());
            row.put("stddev", result.stddev());
            row.put("opsPerSecond", result.opsPerSecond());
            row.put("checksum", result.checksum());
            row.put("samples", result.samples());
            rows.add(row);
        }
        root.put("results", rows);
        root.put("checks", checks);
        return BenchJson.write(root);
    }

    String formatText() {
        StringBuilder out = new StringBuilder();
        out.append(TOOL).append(' ').append(version).append('\n');
        out.append("status: ").append(ok() ? "OK" : "FAILED").append('\n');
        out.append("root: ").append(root).append('\n');
        out.append("environment: ")
                .append(environment.get("osName")).append(' ')
                .append(environment.get("osVersion")).append(" (")
                .append(environment.get("osArch")).append("), Java ")
                .append(environment.get("javaVersion")).append(" (")
                .append(environment.get("javaVendor")).append("), CPUs=")
                .append(environment.get("availableProcessors")).append(", maxHeapBytes=")
                .append(environment.get("maxMemoryBytes")).append('\n');
        out.append("settings: warmupRounds=").append(warmupRounds)
                .append(", rounds=").append(rounds)
                .append(", targetSampleMs=").append(formatNumber(targetSampleMs)).append('\n');
        out.append("results:\n");
        for (Result result : results) {
            out.append("  [").append(result.name()).append("] ")
                    .append(result.description()).append('\n');
            out.append(String.format(Locale.ROOT,
                    "    median=%.3f ns/op  p95=%.3f  min=%.3f  max=%.3f  mean=%.3f  stddev=%.3f  ops/s=%.3f  iterations=%d  checksum=%d%n",
                    result.median(), result.p95(), result.min(), result.max(),
                    result.mean(), result.stddev(), result.opsPerSecond(),
                    result.iterations(), result.checksum()));
        }
        out.append("checks:\n");
        for (Map.Entry<String, Object> entry : checks.entrySet()) {
            out.append("  ").append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        if (!failures.isEmpty()) {
            out.append("failures:\n");
            for (String failure : failures) {
                out.append("  - ").append(failure).append('\n');
            }
        }
        return out.toString();
    }

    private static String formatNumber(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }
}
