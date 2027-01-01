import cc.wecraft.octant.api.util.Numbers;
import cc.wecraft.octant.api.util.Rolls;
import cc.wecraft.octant.api.util.Strings;
import cc.wecraft.octant.api.util.Times;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 通用工具类的离线校验。
 *
 * <p>只覆盖不依赖 Bukkit 的 {@code Times}/{@code Numbers}/{@code Rolls}/{@code Strings}；
 * {@code ItemStacks}/{@code Inventories}/{@code ItemBuilder}/{@code Locations}/
 * {@code Players} 由服务端内的 {@code /probe util} 验证。门禁脚本
 * {@code tools/verify-util.py} 负责编译并运行本类。</p>
 *
 * <p>输出协议：每条断言一行 {@code CHECK <name> <ok|fail> <detail>}，
 * 全部通过退出码 0，否则 1。</p>
 */
public final class UtilCheck {

    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        timesCase();
        numbersCase();
        rollsCase();
        stringsCase();
        System.out.println("SUMMARY checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void timesCase() {
        check("times-parse-ms",
                Times.parse("500ms").equals(Duration.ofMillis(500)),
                Times.parse("500ms").toString());
        check("times-parse-tick",
                Times.parse("3t").equals(Duration.ofMillis(150)),
                Times.parse("3t").toString());
        check("times-parse-compound",
                Times.parse("1h30m").equals(Duration.ofMinutes(90)),
                Times.parse("1h30m").toString());
        check("times-parse-space",
                Times.parse("1d 2h").equals(Duration.ofHours(26)),
                Times.parse("1d 2h").toString());
        check("times-parse-decimal",
                Times.parse("1.5s").equals(Duration.ofMillis(1500)),
                Times.parse("1.5s").toString());
        check("times-parse-case",
                Times.parse("2S").equals(Duration.ofSeconds(2)),
                Times.parse("2S").toString());
        check("times-format-minute",
                Times.format(Duration.ofSeconds(90)).equals("1m30s"),
                Times.format(Duration.ofSeconds(90)));
        check("times-format-millis",
                Times.format(Duration.ofMillis(1500)).equals("1s500ms"),
                Times.format(Duration.ofMillis(1500)));
        check("times-format-full",
                Times.format(Duration.ofDays(1).plusHours(2).plusMinutes(3)
                        .plusSeconds(4).plusMillis(5)).equals("1d2h3m4s5ms"),
                Times.format(Duration.ofDays(1).plusHours(2).plusMinutes(3)
                        .plusSeconds(4).plusMillis(5)));
        check("times-format-zero",
                Times.format(Duration.ZERO).equals("0s"),
                Times.format(Duration.ZERO));
        check("times-format-submillis",
                Times.format(Duration.ofNanos(1)).equals("<1ms"),
                Times.format(Duration.ofNanos(1)));
        check("times-format-negative",
                Times.format(Duration.ofMillis(-1500)).equals("-1s500ms"),
                Times.format(Duration.ofMillis(-1500)));
        check("times-ticks-second",
                Times.ticks(Duration.ofSeconds(1)) == 20L,
                Long.toString(Times.ticks(Duration.ofSeconds(1))));
        check("times-ticks-round",
                Times.ticks(Duration.ofMillis(1234)) == 25L,
                Long.toString(Times.ticks(Duration.ofMillis(1234))));
        check("times-ticks-negative",
                Times.ticks(Duration.ofMillis(-1)) == 0L,
                Long.toString(Times.ticks(Duration.ofMillis(-1))));
        check("times-reject-negative",
                throwsIllegalArgument(() -> Times.parse("-1s")),
                "parse(-1s)");
        check("times-reject-unitless",
                throwsIllegalArgument(() -> Times.parse("12")),
                "parse(12)");
        check("times-reject-garbage",
                throwsIllegalArgument(() -> Times.parse("1x")),
                "parse(1x)");
    }

    private static void numbersCase() {
        check("numbers-clamp-int",
                Numbers.clamp(15, 0, 10) == 10 && Numbers.clamp(-5, 0, 10) == 0,
                Numbers.clamp(15, 0, 10) + "/" + Numbers.clamp(-5, 0, 10));
        check("numbers-clamp-long",
                Numbers.clamp(5L, 10L, 20L) == 10L,
                Long.toString(Numbers.clamp(5L, 10L, 20L)));
        check("numbers-clamp-double-nan",
                Double.isNaN(Numbers.clamp(Double.NaN, 0.0D, 1.0D)),
                Double.toString(Numbers.clamp(Double.NaN, 0.0D, 1.0D)));
        check("numbers-clamp-reject",
                throwsIllegalArgument(() -> Numbers.clamp(1, 10, 0)),
                "clamp(1,10,0)");
        check("numbers-compact-small",
                Numbers.formatCompact(999).equals("999"),
                Numbers.formatCompact(999));
        check("numbers-compact-k",
                Numbers.formatCompact(1500).equals("1.5k"),
                Numbers.formatCompact(1500));
        check("numbers-compact-m",
                Numbers.formatCompact(1_000_000L).equals("1M"),
                Numbers.formatCompact(1_000_000L));
        check("numbers-compact-promote",
                Numbers.formatCompact(999_950L).equals("1M"),
                Numbers.formatCompact(999_950L));
        check("numbers-compact-negative",
                Numbers.formatCompact(-2500L).equals("-2.5k"),
                Numbers.formatCompact(-2500L));
        check("numbers-percent",
                Numbers.formatPercent(0.375D).equals("37.5%"),
                Numbers.formatPercent(0.375D));
        check("numbers-percent-full",
                Numbers.formatPercent(1.0D).equals("100%"),
                Numbers.formatPercent(1.0D));
        check("numbers-percent-negative",
                Numbers.formatPercent(-0.125D).equals("-12.5%"),
                Numbers.formatPercent(-0.125D));
        check("numbers-roman",
                Numbers.roman(1987).equals("MCMLXXXVII"),
                Numbers.roman(1987));
        check("numbers-roman-four",
                Numbers.roman(4).equals("IV"),
                Numbers.roman(4));
        check("numbers-roman-fallback",
                Numbers.roman(0).equals("0") && Numbers.roman(4000).equals("4000"),
                Numbers.roman(0) + "/" + Numbers.roman(4000));
    }

    private static void rollsCase() {
        check("rolls-chance-zero", !Rolls.chance(0.0D), "chance(0)");
        check("rolls-chance-one", Rolls.chance(1.0D), "chance(1)");
        check("rolls-chance-reject",
                throwsIllegalArgument(() -> Rolls.chance(Double.NaN)),
                "chance(NaN)");
        check("rolls-range-single", Rolls.range(7, 7) == 7,
                Integer.toString(Rolls.range(7, 7)));
        boolean bounded = true;
        for (int index = 0; index < 200; index++) {
            int value = Rolls.range(1, 10);
            if (value < 1 || value > 10) {
                bounded = false;
                break;
            }
        }
        check("rolls-range-bounds", bounded, "range(1,10) x200");
        check("rolls-range-reject",
                throwsIllegalArgument(() -> Rolls.range(10, 1)),
                "range(10,1)");

        Map<String, Double> single = new LinkedHashMap<>();
        single.put("only", 1.0D);
        Optional<String> picked = Rolls.pick(single);
        check("rolls-pick-single",
                picked.isPresent() && picked.get().equals("only"),
                picked.toString());

        Map<String, Double> zero = new LinkedHashMap<>();
        zero.put("zero", 0.0D);
        check("rolls-pick-zero", Rolls.pick(zero).isEmpty(),
                Rolls.pick(zero).toString());

        Map<String, Double> negative = new LinkedHashMap<>();
        negative.put("bad", -1.0D);
        check("rolls-pick-negative",
                throwsIllegalArgument(() -> Rolls.pick(negative)),
                "pick(-1)");

        Map<String, Double> nullKey = new LinkedHashMap<>();
        nullKey.put(null, 1.0D);
        check("rolls-pick-null-key",
                throwsIllegalArgument(() -> Rolls.pick(nullKey)),
                "pick(null)");

        Map<String, Double> pair = new LinkedHashMap<>();
        pair.put("left", 1.0D);
        pair.put("right", 1.0D);
        boolean pairSeen = true;
        for (int index = 0; index < 100; index++) {
            Optional<String> value = Rolls.pick(pair);
            if (value.isEmpty()
                    || (!value.get().equals("left") && !value.get().equals("right"))) {
                pairSeen = false;
                break;
            }
        }
        check("rolls-pick-pair", pairSeen, "pick(1:1) x100");
    }

    private static void stringsCase() {
        check("strings-first-non-blank",
                Strings.firstNonBlank((String) null, "  ", " x ").orElse("").equals("x"),
                Strings.firstNonBlank((String) null, "  ", " x ").orElse("<empty>"));
        check("strings-first-non-blank-empty",
                Strings.firstNonBlank((String) null, " ").isEmpty(),
                "all blank");
        check("strings-truncate-short",
                Strings.truncate("abc", 5).equals("abc"),
                Strings.truncate("abc", 5));
        check("strings-truncate-ascii",
                Strings.truncate("abcdef", 4).equals("abcd"),
                Strings.truncate("abcdef", 4));
        check("strings-truncate-ellipsis",
                Strings.truncate("abcdef", 5, "…").equals("abcd…"),
                Strings.truncate("abcdef", 5, "…"));
        check("strings-truncate-codepoint",
                Strings.truncate("中文字符", 3, "…").equals("中文…"),
                Strings.truncate("中文字符", 3, "…"));
        check("strings-truncate-long-ellipsis",
                Strings.truncate("abcdef", 2, "...").equals(".."),
                Strings.truncate("abcdef", 2, "..."));
        check("strings-pad-right",
                Strings.padRight("中", 3).equals("中  "),
                Strings.padRight("中", 3));
        check("strings-pad-left",
                Strings.padLeft("x", 3).equals("  x"),
                Strings.padLeft("x", 3));
        check("strings-capitalize",
                Strings.capitalize("émile").equals("Émile"),
                Strings.capitalize("émile"));
        check("strings-lower-first",
                Strings.lowerFirst("HELLO").equals("hELLO"),
                Strings.lowerFirst("HELLO"));
    }

    private static boolean throwsIllegalArgument(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
        }
        System.out.println("CHECK " + name + " " + (ok ? "ok" : "fail") + " " + detail);
    }
}
