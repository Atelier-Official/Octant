package cc.wecraft.octant.bench;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 基准执行器：自动校准批量大小 + 显式预热 + 多轮采样 + 校验和一致性检查。
 *
 * <p>每个用例先做倍增探测（直到单批 >= 5ms 或达到上限），把每轮测量批大小
 * 校准到约 25ms，保证廉价操作有足够样本、昂贵操作只跑必要次数；随后执行
 * {@code warmupRounds} 轮预热与 {@code rounds} 轮计时采样。计时只用
 * {@link System#nanoTime()}，不引入外部基准框架。</p>
 */
final class BenchHarness {

    static final long CALIBRATION_FLOOR_NANOS = 5_000_000L;
    static final long TARGET_SAMPLE_NANOS = 25_000_000L;
    static final int MAX_CALIBRATION_ITERATIONS = 262_144;
    static final int MAX_ITERATIONS_PER_SAMPLE = 2_000_000;

    private BenchHarness() {
    }

    static BenchReport run(Path root, BenchOptions options, List<BenchCase> cases, String version) {
        List<BenchReport.Result> results = new ArrayList<>();
        Map<String, Object> checks = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();

        for (BenchCase benchCase : cases) {
            String name = benchCase.name();
            try {
                BenchCase.Workload workload = benchCase.setup(root);
                if (workload == null) {
                    throw new IllegalStateException("setup returned null workload");
                }
                Map<String, Object> caseChecks = workload.checks();
                if (caseChecks == null || caseChecks.isEmpty()) {
                    throw new IllegalStateException("workload returned empty checks");
                }
                for (Map.Entry<String, Object> entry : caseChecks.entrySet()) {
                    validateCheck(name, entry.getKey(), entry.getValue());
                    if (checks.put(entry.getKey(), entry.getValue()) != null) {
                        throw new IllegalStateException("duplicate check key: " + entry.getKey());
                    }
                }

                int iterations = calibrate(workload);
                long warmupChecksum = 0L;
                for (int round = 0; round < options.warmupRounds(); round++) {
                    warmupChecksum = workload.run(iterations);
                }
                long expectedChecksum = warmupChecksum;
                boolean hasChecksum = options.warmupRounds() > 0;

                double[] samples = new double[options.rounds()];
                long checksum = 0L;
                for (int round = 0; round < options.rounds(); round++) {
                    long started = System.nanoTime();
                    checksum = workload.run(iterations);
                    long elapsed = System.nanoTime() - started;
                    // 极快 workload 或粗粒度时钟下两次 nanoTime 可能相等：保守按 1ns 计，
                    // 不伪造 0 耗时，也不让粗时钟把整轮基准判死。
                    if (elapsed <= 0L) {
                        elapsed = 1L;
                    }
                    if (hasChecksum && checksum != expectedChecksum) {
                        throw new IllegalStateException("校验和不稳定：预热轮 " + expectedChecksum
                                + "，第 " + (round + 1) + " 轮 " + checksum);
                    }
                    hasChecksum = true;
                    expectedChecksum = checksum;
                    samples[round] = (double) elapsed / iterations;
                }

                BenchStatistics statistics = BenchStatistics.of(samples);
                double median = statistics.median();
                List<Double> sampleList = new ArrayList<>(samples.length);
                for (double sample : samples) {
                    sampleList.add(sample);
                }
                results.add(new BenchReport.Result(
                        name,
                        benchCase.description(),
                        "ns/op",
                        iterations,
                        statistics.min(),
                        statistics.median(),
                        statistics.mean(),
                        statistics.p95(),
                        statistics.max(),
                        statistics.stddev(),
                        1_000_000_000.0D / median,
                        checksum,
                        List.copyOf(sampleList)));
            } catch (Throwable error) {
                failures.add(name + ": " + describe(error));
            }
        }

        return new BenchReport(
                version,
                root.toString(),
                options.warmupRounds(),
                options.rounds(),
                TARGET_SAMPLE_NANOS / 1_000_000.0D,
                environment(),
                results,
                checks,
                failures);
    }

    private static int calibrate(BenchCase.Workload workload) {
        int iterations = 1;
        long elapsed = 0L;
        while (true) {
            long started = System.nanoTime();
            workload.run(iterations);
            elapsed = System.nanoTime() - started;
            if (elapsed <= 0L) {
                elapsed = 1L;
            }
            if (elapsed >= CALIBRATION_FLOOR_NANOS || iterations >= MAX_CALIBRATION_ITERATIONS) {
                break;
            }
            iterations = Math.min(iterations * 2, MAX_CALIBRATION_ITERATIONS);
        }
        double nanosPerOp = (double) elapsed / iterations;
        long target = (long) Math.ceil(TARGET_SAMPLE_NANOS / Math.max(1.0D, nanosPerOp));
        return (int) Math.max(1L, Math.min(MAX_ITERATIONS_PER_SAMPLE, target));
    }

    private static void validateCheck(String caseName, String key, Object value) {
        if (key == null || key.isBlank()) {
            throw new IllegalStateException(caseName + " 含空检查键");
        }
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof Integer || value instanceof Long) {
            return;
        }
        if (value instanceof Number number) {
            if (Double.isFinite(number.doubleValue())) {
                return;
            }
            throw new IllegalStateException(caseName + " 检查值不是有限数字: " + key + "=" + value);
        }
        throw new IllegalStateException(caseName + " 检查值类型不受支持: " + key + " ("
                + value.getClass().getName() + ")");
    }

    private static Map<String, Object> environment() {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("osName", System.getProperty("os.name", "unknown"));
        env.put("osVersion", System.getProperty("os.version", "unknown"));
        env.put("osArch", System.getProperty("os.arch", "unknown"));
        env.put("javaVersion", System.getProperty("java.version", "unknown"));
        env.put("javaVendor", System.getProperty("java.vendor", "unknown"));
        env.put("javaVmName", System.getProperty("java.vm.name", "unknown"));
        env.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        env.put("maxMemoryBytes", Runtime.getRuntime().maxMemory());
        String cpu = cpuModel();
        if (!cpu.isBlank()) {
            env.put("cpuModel", cpu);
        }
        return env;
    }

    private static String cpuModel() {
        String direct = System.getenv("PROCESSOR_IDENTIFIER");
        if (direct != null && !direct.isBlank()) {
            return direct.trim();
        }
        String os = System.getProperty("os.name", "");
        if (os.toLowerCase(java.util.Locale.ROOT).contains("linux")) {
            Path cpuinfo = Path.of("/proc/cpuinfo");
            try {
                for (String line : java.nio.file.Files.readAllLines(cpuinfo)) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && line.substring(0, colon).trim().equals("model name")) {
                        return line.substring(colon + 1).trim();
                    }
                }
            } catch (java.io.IOException ignored) {
                // 读不到 cpuinfo 时仅报告 os.arch，不让环境快照阻断基准。
            }
        }
        return "";
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        if (error instanceof java.lang.reflect.InvocationTargetException && error.getCause() != null) {
            return describe(error.getCause());
        }
        return error.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
