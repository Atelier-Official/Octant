package cc.wecraft.octant.internal.action;

import java.util.Locale;

/** 运行时时间解析：tick / 500ms / 1s / 2m。 */
final class ActionTicks {

    private ActionTicks() {
    }

    static long parse(Object raw, long fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return Math.max(0L, Math.round(number.doubleValue()));
        }
        String text = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return fallback;
        }
        try {
            if (text.endsWith("ms")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 2)) / 50.0D));
            }
            if (text.endsWith("t")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1))));
            }
            if (text.endsWith("s")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 20.0D));
            }
            if (text.endsWith("m")) {
                return Math.max(1L, Math.round(Double.parseDouble(text.substring(0, text.length() - 1)) * 1200.0D));
            }
            return Math.max(0L, Math.round(Double.parseDouble(text)));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
