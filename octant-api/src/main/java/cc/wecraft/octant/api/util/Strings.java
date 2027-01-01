package cc.wecraft.octant.api.util;

import java.util.Objects;
import java.util.Optional;

/**
 * 文本裁剪、补齐与首字母大小写工具。
 *
 * <p>面向菜单、聊天提示与配置回退：这些场景经常需要“超长截断”“按宽度补空格”
 * 和“取第一个非空配置”。所有方法都不依赖 Bukkit，也不解析颜色或 MiniMessage，
 * 文本渲染仍由 {@code api.text} 负责。</p>
 *
 * <p>长度按 Unicode 码点计算，不按字节、也不按东亚显示宽度计算；需要视觉宽度
 * 时由 UI 层用字体度量自行处理。</p>
 */
public final class Strings {

    private Strings() {
    }

    /**
     * 返回第一个非空白字符串，已去除首尾空白；全部为空时返回空。
     */
    public static Optional<String> firstNonBlank(String... values) {
        Objects.requireNonNull(values, "values");
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return Optional.of(value.trim());
            }
        }
        return Optional.empty();
    }

    /**
     * 按码点截断，不加省略号；{@code maxCodePoints <= 0} 返回空串。
     */
    public static String truncate(String text, int maxCodePoints) {
        return truncate(text, maxCodePoints, "");
    }

    /**
     * 按码点截断并追加省略号。
     *
     * <p>省略号本身也计入总长度；省略号比上限还长时只保留省略号的前缀。
     * 文本未超长时原样返回，不会追加省略号。</p>
     */
    public static String truncate(String text, int maxCodePoints, String ellipsis) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(ellipsis, "ellipsis");
        if (maxCodePoints <= 0) {
            return "";
        }

        int total = text.codePointCount(0, text.length());
        if (total <= maxCodePoints) {
            return text;
        }

        int ellipsisPoints = ellipsis.codePointCount(0, ellipsis.length());
        if (ellipsisPoints >= maxCodePoints) {
            int end = ellipsis.offsetByCodePoints(0, maxCodePoints);
            return ellipsis.substring(0, end);
        }

        int keep = maxCodePoints - ellipsisPoints;
        int end = text.offsetByCodePoints(0, keep);
        return text.substring(0, end) + ellipsis;
    }

    /**
     * 右侧补空格到指定码点宽度；已达到或超过宽度时原样返回。
     */
    public static String padRight(String text, int width) {
        Objects.requireNonNull(text, "text");
        int missing = width - text.codePointCount(0, text.length());
        return missing <= 0 ? text : text + " ".repeat(missing);
    }

    /**
     * 左侧补空格到指定码点宽度；已达到或超过宽度时原样返回。
     */
    public static String padLeft(String text, int width) {
        Objects.requireNonNull(text, "text");
        int missing = width - text.codePointCount(0, text.length());
        return missing <= 0 ? text : " ".repeat(missing) + text;
    }

    /**
     * 首码点大写，其余字符不变；空串原样返回。
     */
    public static String capitalize(String text) {
        Objects.requireNonNull(text, "text");
        if (text.isEmpty()) {
            return text;
        }
        int first = text.codePointAt(0);
        int firstLength = Character.charCount(first);
        return new StringBuilder(text.length())
                .appendCodePoint(Character.toUpperCase(first))
                .append(text, firstLength, text.length())
                .toString();
    }

    /**
     * 首码点小写，其余字符不变；空串原样返回。
     */
    public static String lowerFirst(String text) {
        Objects.requireNonNull(text, "text");
        if (text.isEmpty()) {
            return text;
        }
        int first = text.codePointAt(0);
        int firstLength = Character.charCount(first);
        return new StringBuilder(text.length())
                .appendCodePoint(Character.toLowerCase(first))
                .append(text, firstLength, text.length())
                .toString();
    }
}
