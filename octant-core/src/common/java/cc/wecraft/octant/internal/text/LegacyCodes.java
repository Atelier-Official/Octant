package cc.wecraft.octant.internal.text;

/**
 * 可选的旧式 & 颜色码转换。
 *
 * <p>只做有明确映射的字符：颜色与常见装饰；不处理 &#xRRGGBB、不解析 JSON。
 * 该转换默认关闭，开启后仍会走同一条安全的 TextParser，而不是 Bukkit 的
 * translateAlternateColorCodes，避免把玩家输入带入旧版渲染路径。</p>
 */
final class LegacyCodes {

    private LegacyCodes() {
    }

    static String toTags(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder output = new StringBuilder(input.length() + 8);
        for (int i = 0; i < input.length(); i++) {
            char current = input.charAt(i);
            if (current != '&' || i + 1 >= input.length()) {
                output.append(current);
                continue;
            }
            char code = Character.toLowerCase(input.charAt(i + 1));
            String tag = switch (code) {
                case '0' -> "black";
                case '1' -> "dark_blue";
                case '2' -> "dark_green";
                case '3' -> "dark_aqua";
                case '4' -> "dark_red";
                case '5' -> "dark_purple";
                case '6' -> "gold";
                case '7' -> "gray";
                case '8' -> "dark_gray";
                case '9' -> "blue";
                case 'a' -> "green";
                case 'b' -> "aqua";
                case 'c' -> "red";
                case 'd' -> "light_purple";
                case 'e' -> "yellow";
                case 'f' -> "white";
                case 'k' -> "obfuscated";
                case 'l' -> "bold";
                case 'm' -> "strikethrough";
                case 'n' -> "underlined";
                case 'o' -> "italic";
                case 'r' -> "reset";
                default -> null;
            };
            if (tag == null) {
                output.append(current);
                continue;
            }
            output.append('<').append(tag).append('>');
            i++;
        }
        return output.toString();
    }
}
