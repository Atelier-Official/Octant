package cc.wecraft.octant.api.util;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * 时间文本与 {@link Duration} 的互转。
 *
 * <p>语法与模块配置保持一致：{@code ms}/{@code s}/{@code m}/{@code h}/{@code t}/{@code d}，
 * 其中 {@code t} 是 Minecraft tick（50 ms）。配置里的单个时长写成 {@code 12s}；
 * 本工具额外接受组合写法 {@code 1h30m}、{@code 1d 2h}，方便命令参数与业务配置复用。</p>
 *
 * <p>{@link #format(Duration)} 按天/时/分/秒/毫秒输出最短可读形式，例如
 * {@code 1m30s}、{@code 1s500ms}；不足 1 ms 的非零时长输出 {@code <1ms}。
 * 负数时长在 {@code parse} 中直接拒绝，在 {@code format} 中保留负号。</p>
 */
public final class Times {

    /** 一个 Minecraft tick 的毫秒数。 */
    public static final long TICK_MILLIS = 50L;

    private static final long SECOND_MILLIS = 1_000L;
    private static final long MINUTE_MILLIS = 60_000L;
    private static final long HOUR_MILLIS = 3_600_000L;
    private static final long DAY_MILLIS = 86_400_000L;

    private Times() {
    }

    /**
     * 解析时长文本，支持单段或组合段。
     *
     * <p>示例：{@code 500ms}、{@code 3t}、{@code 1h30m}、{@code 1d 2h}。
     * 单位不区分大小写，段与段之间允许空白；负数、空串、缺单位或未知单位抛
     * {@link IllegalArgumentException}。</p>
     */
    public static Duration parse(String text) {
        String value = Objects.requireNonNull(text, "text").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("duration must not be blank");
        }

        int index = 0;
        boolean negative = false;
        char sign = value.charAt(0);
        if (sign == '-' || sign == '+') {
            negative = sign == '-';
            index++;
        }

        double totalMillis = 0.0D;
        boolean parsed = false;
        while (index < value.length()) {
            while (index < value.length() && Character.isWhitespace(value.charAt(index))) {
                index++;
            }
            if (index >= value.length()) {
                break;
            }

            int numberStart = index;
            boolean dot = false;
            while (index < value.length()) {
                char current = value.charAt(index);
                if (Character.isDigit(current)) {
                    index++;
                } else if (current == '.' && !dot) {
                    dot = true;
                    index++;
                } else {
                    break;
                }
            }
            String numberText = value.substring(numberStart, index);
            if (numberText.isEmpty() || numberText.equals(".")) {
                throw invalid(text);
            }

            int unitStart = index;
            while (index < value.length() && Character.isLetter(value.charAt(index))) {
                index++;
            }
            String unit = value.substring(unitStart, index).toLowerCase(Locale.ROOT);
            long factor = switch (unit) {
                case "ms" -> 1L;
                case "t" -> TICK_MILLIS;
                case "s" -> SECOND_MILLIS;
                case "m" -> MINUTE_MILLIS;
                case "h" -> HOUR_MILLIS;
                case "d" -> DAY_MILLIS;
                default -> throw invalid(text);
            };

            double amount;
            try {
                amount = Double.parseDouble(numberText);
            } catch (NumberFormatException error) {
                throw invalid(text);
            }
            if (!Double.isFinite(amount)) {
                throw invalid(text);
            }
            totalMillis += amount * factor;
            if (!Double.isFinite(totalMillis) || totalMillis > Long.MAX_VALUE) {
                throw new IllegalArgumentException("duration is too large: " + text);
            }
            parsed = true;
        }

        if (!parsed) {
            throw invalid(text);
        }
        if (negative && totalMillis > 0) {
            throw new IllegalArgumentException("duration must not be negative: " + text);
        }
        return Duration.ofMillis(Math.round(totalMillis));
    }

    /**
     * 输出最短可读时长。
     *
     * <p>{@code 90s} 输出 {@code 1m30s}，{@code 1500ms} 输出 {@code 1s500ms}；
     * 毫秒以下按 {@code <1ms} 表示，避免把非零时长显示成 {@code 0ms}。</p>
     */
    public static String format(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isZero()) {
            return "0s";
        }
        if (duration.isNegative()) {
            return "-" + format(duration.negated());
        }

        long millis = duration.toMillis();
        if (millis == 0L) {
            return "<1ms";
        }

        long days = millis / DAY_MILLIS;
        millis %= DAY_MILLIS;
        long hours = millis / HOUR_MILLIS;
        millis %= HOUR_MILLIS;
        long minutes = millis / MINUTE_MILLIS;
        millis %= MINUTE_MILLIS;
        long seconds = millis / SECOND_MILLIS;
        long remainder = millis % SECOND_MILLIS;

        StringBuilder result = new StringBuilder();
        if (days > 0) {
            result.append(days).append('d');
        }
        if (hours > 0) {
            result.append(hours).append('h');
        }
        if (minutes > 0) {
            result.append(minutes).append('m');
        }
        if (seconds > 0) {
            result.append(seconds).append('s');
        }
        if (remainder > 0) {
            result.append(remainder).append("ms");
        }
        return result.toString();
    }

    /**
     * 把时长换算成 tick，按四舍五入取整；负数按 0 处理。
     */
    public static long ticks(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isNegative()) {
            return 0L;
        }
        return Math.round(duration.toMillis() / (double) TICK_MILLIS);
    }

    private static IllegalArgumentException invalid(String text) {
        return new IllegalArgumentException(
                "duration must use ms/s/m/h/t/d units, got: " + text);
    }
}
