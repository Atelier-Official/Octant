package cc.wecraft.octant.api.util;

import java.util.Locale;

/**
 * 数值裁剪与展示格式化。
 *
 * <p>只处理展示层和命令输入层最常见的三件事：把数值夹到区间、把大数压成
 * {@code 1.5k}/{@code 2.3M}、把等级转成罗马数字。所有方法都是纯函数，
 * 不依赖 Bukkit，也不做四舍五入以外的业务含义解释。</p>
 */
public final class Numbers {

    private static final String[] COMPACT_UNITS = {"k", "M", "B", "T", "Q"};
    private static final int[] ROMAN_VALUES = {
            1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1
    };
    private static final String[] ROMAN_SYMBOLS = {
            "M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"
    };

    private Numbers() {
    }

    /**
     * 把 {@code value} 夹到 {@code [min, max]}；{@code min > max} 视为调用错误。
     */
    public static int clamp(int value, int min, int max) {
        requireRange(min, max);
        return Math.min(max, Math.max(min, value));
    }

    /**
     * 把 {@code value} 夹到 {@code [min, max]}；{@code min > max} 视为调用错误。
     */
    public static long clamp(long value, long min, long max) {
        requireRange(min, max);
        return Math.min(max, Math.max(min, value));
    }

    /**
     * 把 {@code value} 夹到 {@code [min, max]}；NaN 原样返回，便于调用方继续传播。
     */
    public static double clamp(double value, double min, double max) {
        if (Double.compare(min, max) > 0) {
            throw new IllegalArgumentException("min must be <= max");
        }
        if (Double.isNaN(value)) {
            return value;
        }
        return Math.min(max, Math.max(min, value));
    }

    /**
     * 大数紧凑显示：{@code 1500 -> 1.5k}、{@code 1000000 -> 1M}。
     *
     * <p>保留一位小数并去掉末尾 {@code .0}；超过 {@code Q}（10^15）后不再升位。
     * 四舍五入后达到 1000 的会继续进位，例如 {@code 999950 -> 1M}。</p>
     */
    public static String formatCompact(long value) {
        if (value > -1000L && value < 1000L) {
            return Long.toString(value);
        }

        double scaled = value;
        int unit = -1;
        while (Math.abs(scaled) >= 1000.0D && unit < COMPACT_UNITS.length - 1) {
            scaled /= 1000.0D;
            unit++;
        }

        String text = oneDecimal(scaled);
        if (Math.abs(Double.parseDouble(text)) >= 1000.0D && unit < COMPACT_UNITS.length - 1) {
            scaled /= 1000.0D;
            unit++;
            text = oneDecimal(scaled);
        }
        return text + COMPACT_UNITS[unit];
    }

    /**
     * 比例显示：{@code 0.375 -> 37.5%}、{@code 1 -> 100%}。
     *
     * <p>参数是比例而不是百分数；保留一位小数并去掉末尾 {@code .0}。
     * 非有限值抛 {@link IllegalArgumentException}。</p>
     */
    public static String formatPercent(double ratio) {
        if (!Double.isFinite(ratio)) {
            throw new IllegalArgumentException("ratio must be finite");
        }
        return oneDecimal(ratio * 100.0D) + "%";
    }

    /**
     * 等级转大写罗马数字；超出 {@code 1..3999} 时退回十进制字符串。
     *
     * <p>退回而不是抛异常，是为了让 {@code 0} 级、负等级或超长等级仍能安全显示。</p>
     */
    public static String roman(int value) {
        if (value <= 0 || value > 3999) {
            return Integer.toString(value);
        }
        StringBuilder result = new StringBuilder();
        int remaining = value;
        for (int index = 0; index < ROMAN_VALUES.length; index++) {
            while (remaining >= ROMAN_VALUES[index]) {
                result.append(ROMAN_SYMBOLS[index]);
                remaining -= ROMAN_VALUES[index];
            }
        }
        return result.toString();
    }

    private static String oneDecimal(double value) {
        String text = String.format(Locale.ROOT, "%.1f", value);
        return text.endsWith(".0") ? text.substring(0, text.length() - 2) : text;
    }

    private static void requireRange(long min, long max) {
        if (min > max) {
            throw new IllegalArgumentException("min must be <= max");
        }
    }
}
