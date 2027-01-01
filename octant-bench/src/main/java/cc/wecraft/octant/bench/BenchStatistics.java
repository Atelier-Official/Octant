package cc.wecraft.octant.bench;

import java.util.Arrays;

/**
 * 单用例多轮采样的描述统计：全量保留样本，报告中位数与 p95 防回归。
 */
record BenchStatistics(
        double min,
        double median,
        double mean,
        double p95,
        double max,
        double stddev
) {

    static BenchStatistics of(double[] samples) {
        if (samples == null || samples.length == 0) {
            throw new IllegalArgumentException("samples must not be empty");
        }
        for (double sample : samples) {
            if (!Double.isFinite(sample) || sample <= 0.0D) {
                throw new IllegalArgumentException("sample must be positive finite, got " + sample);
            }
        }
        double[] sorted = Arrays.copyOf(samples, samples.length);
        Arrays.sort(sorted);
        double sum = 0.0D;
        for (double sample : samples) {
            sum += sample;
        }
        double mean = sum / samples.length;
        double squares = 0.0D;
        for (double sample : samples) {
            double delta = sample - mean;
            squares += delta * delta;
        }
        double stddev = Math.sqrt(squares / samples.length);
        int middle = sorted.length / 2;
        double median = sorted.length % 2 == 1
                ? sorted[middle]
                : (sorted[middle - 1] + sorted[middle]) / 2.0D;
        // 最近秩法 p95：保证返回真实样本值，不被均值平滑掩盖长尾。
        int rank = (int) Math.ceil(0.95D * sorted.length);
        int p95Index = Math.max(0, Math.min(sorted.length - 1, rank - 1));
        return new BenchStatistics(
                sorted[0],
                median,
                mean,
                sorted[p95Index],
                sorted[sorted.length - 1],
                stddev);
    }
}
