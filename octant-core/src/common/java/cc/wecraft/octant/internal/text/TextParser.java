package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextDiagnostic;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 自研 MiniMessage 子集解析器。
 *
 * <p>解析只做三件事：切分字面文本与标签、维护样式栈、把样式和交互转成
 * Adventure 的不可变 Style。占位符不在这里处理，留给渲染阶段做纯文本插入，
 * 从结构上杜绝“玩家名被二次解析成标签”。</p>
 *
 * <p>P1 支持颜色、装饰、reset、渐变、彩虹、click、hover(show_text)、key、
 * lang、newline、font；不支持 nbt/template/transition/custom resolver。扩展
 * 标签必须走服务端注册，玩家输入永远不可达。</p>
 */
final class TextParser {

    private static final List<String> TAG_SUGGESTIONS = List.of(
            "red", "color", "bold", "gradient", "rainbow", "click", "hover", "newline", "reset"
    );

    private final String raw;
    private final TextContext context;
    private final int maxDepth;
    private final boolean permissive;
    private final List<ParsedText.Node> nodes = new ArrayList<>();
    private final List<TextDiagnostic> diagnostics = new ArrayList<>();
    private final Deque<Frame> frames = new ArrayDeque<>();

    private Style style = Style.empty();
    private ParsedText.Gradient gradient;
    private ParsedText.Rainbow rainbow;
    private int cursor;

    TextParser(String raw, TextContext context, int maxDepth, boolean permissive) {
        this.raw = raw;
        this.context = context;
        this.maxDepth = maxDepth;
        this.permissive = permissive;
    }

    ParsedText parse() {
        while (cursor < raw.length()) {
            char current = raw.charAt(cursor);
            if (current == '\\' && cursor + 1 < raw.length()) {
                // 只把 \< 和 \\ 当作转义；其他反斜杠保留，避免吞掉 Windows 路径。
                char next = raw.charAt(cursor + 1);
                if (next == '<' || next == '\\') {
                    appendText(String.valueOf(next));
                    cursor += 2;
                    continue;
                }
            }
            if (current == '\\') {
                // 非转义反斜杠按字面文本处理；同时必须前进一格，否则下面的
                // “查找下一个反斜杠”会返回当前位置，导致死循环。
                appendText("\\");
                cursor++;
                continue;
            }
            if (current == '<') {
                int end = raw.indexOf('>', cursor + 1);
                if (end < 0) {
                    diagnostic("TEXT001", cursor, "标签缺少结尾 '>'", "补上 '>' 或转义 '<'");
                    appendText(raw.substring(cursor));
                    cursor = raw.length();
                    break;
                }
                String token = raw.substring(cursor + 1, end).trim();
                parseToken(token, cursor);
                cursor = end + 1;
                continue;
            }
            int nextTag = raw.indexOf('<', cursor);
            int nextEscape = raw.indexOf('\\', cursor);
            int next = raw.length();
            if (nextTag >= 0) {
                next = Math.min(next, nextTag);
            }
            if (nextEscape >= 0) {
                next = Math.min(next, nextEscape);
            }
            appendText(raw.substring(cursor, next));
            cursor = next;
        }

        for (Frame frame : new ArrayList<>(frames)) {
            diagnostic("TEXT001", cursor, "标签未闭合: " + frame.name(), "补上 </" + frame.name() + ">");
        }
        return new ParsedText(raw, context, nodes, diagnostics);
    }

    private void parseToken(String token, int offset) {
        if (token.isEmpty()) {
            diagnostic("TEXT002", offset, "空标签", "使用 <red> 或 </red>");
            return;
        }
        if (token.startsWith("/") || token.startsWith("!")) {
            closeTag(token.substring(1), offset);
            return;
        }
        openTag(token, offset);
    }

    private void openTag(String token, int offset) {
        Tag tag = splitTag(token, offset);
        if (tag == null) {
            if (permissive) {
                appendText("<" + token + ">");
            }
            return;
        }
        String name = tag.name();
        if (name.equals("newline") || name.equals("br")) {
            nodes.add(new ParsedText.BreakNode());
            return;
        }
        if (name.equals("reset")) {
            style = Style.empty();
            gradient = null;
            rainbow = null;
            frames.clear();
            return;
        }
        if (name.startsWith("#") || isColorName(name)) {
            applyColor(name, name, offset);
            return;
        }
        if (name.equals("color")) {
            if (tag.args().size() != 1) {
                diagnostic("TEXT005", offset, "<color> 需要 1 个颜色参数", "例如 <color:#ff0000>");
                return;
            }
            applyColor(name, tag.args().get(0), offset);
            return;
        }
        TextDecoration decoration = decoration(name);
        if (decoration != null) {
            pushStyle(name, style.decoration(decoration, true));
            return;
        }
        if ("gradient".equals(name)) {
            applyGradient(tag, offset);
            return;
        }
        if ("rainbow".equals(name)) {
            applyRainbow(tag, offset);
            return;
        }
        if ("click".equals(name)) {
            applyClick(tag, offset);
            return;
        }
        if ("hover".equals(name)) {
            applyHover(tag, offset);
            return;
        }
        if ("font".equals(name)) {
            applyFont(tag, offset);
            return;
        }
        if ("key".equals(name)) {
            if (tag.args().size() != 1) {
                diagnostic("TEXT005", offset, "<key> 需要 1 个键位名", "例如 <key:key.jump>");
                return;
            }
            nodes.add(new ParsedText.FixedNode(Component.keybind(tag.args().get(0), style)));
            return;
        }
        if ("lang".equals(name)) {
            if (tag.args().size() != 1) {
                diagnostic("TEXT005", offset, "<lang> 需要 1 个翻译键", "例如 <lang:block.minecraft.stone>");
                return;
            }
            nodes.add(new ParsedText.FixedNode(Component.translatable(tag.args().get(0), style)));
            return;
        }
        diagnostic("TEXT002", offset, "未知标签: " + name,
                "最接近的合法标签: " + suggest(name));
        if (permissive) {
            // strict=false 时保留字面量，让运维能看到哪里写错；strict=true 由
            // SimpleTextService 直接抛出，避免“看似渲染成功但内容丢失”。
            appendText("<" + token + ">");
        }
    }

    private void applyColor(String frameName, String value, int offset) {
        TextColor color = parseColor(value);
        if (color == null) {
            diagnostic("TEXT003", offset, "非法颜色: " + value,
                    "使用命名色或 #rrggbb");
            return;
        }
        pushStyle(frameName, style.color(color));
    }

    private void applyGradient(Tag tag, int offset) {
        if (tag.args().size() < 2) {
            diagnostic("TEXT005", offset, "<gradient> 至少需要 2 个颜色", "例如 <gradient:red:blue>");
            return;
        }
        int colorCount = tag.args().size();
        int phaseIndex = -1;
        // 文档约定第三个参数是相位；但如果第三个参数是颜色名，也允许写成
        // 三色渐变。用“最后一个参数是否能解析为 0..1 数字”来区分。
        if (tag.args().size() >= 3 && isPhase(tag.args().get(tag.args().size() - 1))) {
            phaseIndex = tag.args().size() - 1;
            colorCount--;
        }
        if (colorCount > 3) {
            diagnostic("TEXT005", offset, "渐变颜色最多 3 个", "拆分标签或减少颜色");
            return;
        }
        List<TextColor> colors = new ArrayList<>();
        for (int i = 0; i < colorCount; i++) {
            TextColor color = parseColor(tag.args().get(i));
            if (color == null) {
                diagnostic("TEXT003", offset, "非法渐变色: " + tag.args().get(i), "使用命名色或 #rrggbb");
                return;
            }
            colors.add(color);
        }
        float phase = 0f;
        if (phaseIndex >= 0) {
            phase = parsePhase(tag.args().get(phaseIndex), offset);
        }
        if (frames.size() >= maxDepth) {
            diagnostic("TEXT006", offset, "嵌套超过上限 " + maxDepth, "拆分模板或减少标签层数");
            return;
        }
        pushFrame("gradient", style, gradient, rainbow);
        gradient = new ParsedText.Gradient(colors, phase);
    }

    private void applyRainbow(Tag tag, int offset) {
        if (tag.args().size() > 1) {
            diagnostic("TEXT005", offset, "<rainbow> 最多 1 个参数", "使用 <rainbow> 或 <rainbow:2>");
            return;
        }
        float phase = 0f;
        boolean reversed = false;
        if (!tag.args().isEmpty()) {
            String value = tag.args().get(0);
            reversed = value.startsWith("!");
            if (reversed) {
                value = value.substring(1);
            }
            if (!value.isBlank()) {
                phase = parseRainbowPhase(value, offset);
            }
        }
        if (frames.size() >= maxDepth) {
            diagnostic("TEXT006", offset, "嵌套超过上限 " + maxDepth, "拆分模板或减少标签层数");
            return;
        }
        pushFrame("rainbow", style, gradient, rainbow);
        rainbow = new ParsedText.Rainbow(phase, reversed);
    }

    private void applyClick(Tag tag, int offset) {
        if (context == TextContext.GUI) {
            diagnostic("TEXT010", offset, "GUI 上下文禁止 click 标签", "菜单标题改用纯文本或颜色");
            return;
        }
        if (tag.args().size() != 2) {
            diagnostic("TEXT005", offset, "<click> 需要动作与值", "例如 <click:run_command:'/spawn'>");
            return;
        }
        String action = tag.args().get(0).toLowerCase();
        String value = tag.args().get(1);
        ClickEvent event;
        try {
            event = switch (action) {
                case "run_command" -> {
                    if (!value.startsWith("/")) {
                        diagnostic("TEXT004", offset, "run_command 必须以 / 开头", "补上 /");
                        yield null;
                    }
                    yield ClickEvent.runCommand(value);
                }
                case "suggest_command" -> ClickEvent.suggestCommand(value);
                case "open_url" -> {
                    if (!(value.startsWith("https://") || value.startsWith("http://"))) {
                        diagnostic("TEXT009", offset, "只允许 http/https 链接", "使用 https://");
                        yield null;
                    }
                    yield ClickEvent.openUrl(URI.create(value).toString());
                }
                case "copy_to_clipboard" -> ClickEvent.copyToClipboard(value);
                case "change_page" -> {
                    int page = parsePositiveInt(value, offset);
                    if (page < 1) {
                        yield null;
                    }
                    yield ClickEvent.changePage(page);
                }
                default -> {
                    diagnostic("TEXT004", offset, "未知交互动作: " + action,
                            "允许 run_command/suggest_command/open_url/copy_to_clipboard/change_page");
                    yield null;
                }
            };
        } catch (IllegalArgumentException error) {
            diagnostic("TEXT004", offset, "交互参数非法: " + value, "检查命令或 URI");
            return;
        }
        if (event != null) {
            pushStyle("click", style.clickEvent(event));
        }
    }

    private void applyHover(Tag tag, int offset) {
        if (context == TextContext.GUI) {
            diagnostic("TEXT010", offset, "GUI 上下文禁止 hover 标签", "菜单标题改用纯文本");
            return;
        }
        if (tag.args().size() != 2) {
            diagnostic("TEXT005", offset, "<hover> 需要动作与文本", "例如 <hover:show_text:'提示'>");
            return;
        }
        if (!"show_text".equals(tag.args().get(0).toLowerCase())) {
            diagnostic("TEXT004", offset, "P1 hover 只支持 show_text", "使用 hover:show_text");
            return;
        }
        pushStyle("hover", style.hoverEvent(HoverEvent.showText(Component.text(tag.args().get(1)))));
    }

    private void applyFont(Tag tag, int offset) {
        if (tag.args().isEmpty()) {
            diagnostic("TEXT005", offset, "<font> 需要 1 个字体键", "例如 <font:minecraft:default>");
            return;
        }
        // 字体键本身含冒号；文档允许不写成 <font:'minecraft:default'>，
        // 因此把被冒号切开的片段重新拼回一个 key。
        String key = String.join(":", tag.args());
        try {
            pushStyle("font", style.font(Key.key(key)));
        } catch (RuntimeException error) {
            diagnostic("TEXT003", offset, "非法字体: " + key, "使用 namespace:key");
        }
    }

    private void closeTag(String rawName, int offset) {
        String name = canonicalName(rawName);
        int match = -1;
        int index = 0;
        for (Frame frame : frames) {
            if (frame.name.equals(name)) {
                match = index;
                break;
            }
            index++;
        }
        if (match < 0) {
            diagnostic("TEXT001", offset, "闭合标签没有对应开始: " + rawName, "检查标签顺序");
            return;
        }
        Frame frame = null;
        for (int i = 0; i <= match; i++) {
            frame = frames.pop();
        }
        if (frame != null) {
            style = frame.previousStyle;
            gradient = frame.previousGradient;
            rainbow = frame.previousRainbow;
        }
    }

    private void pushStyle(String name, Style next) {
        if (frames.size() >= maxDepth) {
            diagnostic("TEXT006", cursor, "嵌套超过上限 " + maxDepth, "拆分模板或减少标签层数");
            return;
        }
        frames.push(new Frame(canonicalName(name), style, gradient, rainbow));
        style = next;
    }

    private void pushFrame(String name, Style previousStyle,
                           ParsedText.Gradient previousGradient, ParsedText.Rainbow previousRainbow) {
        if (frames.size() >= maxDepth) {
            diagnostic("TEXT006", cursor, "嵌套超过上限 " + maxDepth, "拆分模板或减少标签层数");
            return;
        }
        frames.push(new Frame(canonicalName(name), previousStyle, previousGradient, previousRainbow));
    }

    private void appendText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        nodes.add(new ParsedText.PlainNode(text, style, gradient, rainbow));
    }

    private static TextDecoration decoration(String name) {
        return switch (canonicalName(name)) {
            case "bold", "b" -> TextDecoration.BOLD;
            case "italic", "i" -> TextDecoration.ITALIC;
            case "underlined", "u" -> TextDecoration.UNDERLINED;
            case "strikethrough", "st" -> TextDecoration.STRIKETHROUGH;
            case "obfuscated", "obf" -> TextDecoration.OBFUSCATED;
            default -> null;
        };
    }

    private static boolean isColorName(String name) {
        return NamedTextColor.NAMES.value(canonicalName(name)) != null;
    }

    private static String canonicalName(String name) {
        String value = name == null ? "" : name.trim().toLowerCase().replace('-', '_');
        return switch (value) {
            case "b" -> "bold";
            case "i" -> "italic";
            case "u" -> "underlined";
            case "st" -> "strikethrough";
            case "obf" -> "obfuscated";
            default -> value;
        };
    }

    private TextColor parseColor(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        if (text.startsWith("#") || text.startsWith("0x") || text.startsWith("0X")) {
            String hex = text.startsWith("#") ? text.substring(1)
                    : text.startsWith("0x") || text.startsWith("0X") ? text.substring(2) : text;
            try {
                if (hex.length() == 3) {
                    hex = "" + hex.charAt(0) + hex.charAt(0)
                            + hex.charAt(1) + hex.charAt(1)
                            + hex.charAt(2) + hex.charAt(2);
                }
                if (hex.length() != 6) {
                    return null;
                }
                return TextColor.color(Integer.parseInt(hex, 16));
            } catch (NumberFormatException error) {
                return null;
            }
        }
        NamedTextColor named = NamedTextColor.NAMES.value(canonicalName(text));
        return named;
    }

    private Tag splitTag(String token, int offset) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (ch == '\\' && quoted && i + 1 < token.length()) {
                current.append(token.charAt(i + 1));
                i++;
                continue;
            }
            if (ch == '\'') {
                quoted = !quoted;
                continue;
            }
            if (ch == ':' && !quoted) {
                parts.add(current.toString().trim());
                current.setLength(0);
                continue;
            }
            current.append(ch);
        }
        if (quoted) {
            diagnostic("TEXT008", offset, "参数引号未闭合", "补上单引号");
            return null;
        }
        parts.add(current.toString().trim());
        if (parts.isEmpty() || parts.get(0).isEmpty()) {
            diagnostic("TEXT002", offset, "标签名为空", "例如 <red>");
            return null;
        }
        if (parts.size() - 1 > 8) {
            diagnostic("TEXT005", offset, "标签参数超过 8 个", "减少参数");
            return null;
        }
        return new Tag(canonicalName(parts.get(0)), parts.subList(1, parts.size()));
    }

    private float parsePhase(String value, int offset) {
        try {
            float phase = Float.parseFloat(value);
            if (phase < 0f || phase > 1f) {
                diagnostic("TEXT005", offset, "相位必须在 0..1", "使用 0.5");
                return 0f;
            }
            return phase;
        } catch (NumberFormatException error) {
            diagnostic("TEXT005", offset, "相位不是数字: " + value, "使用 0..1 的小数");
            return 0f;
        }
    }

    private static boolean isPhase(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            float phase = Float.parseFloat(value);
            return phase >= 0f && phase <= 1f;
        } catch (NumberFormatException error) {
            return false;
        }
    }

    /** 彩虹相位允许任意有限小数；文档示例 <rainbow:2> 不能被 0..1 限制误杀。 */
    private float parseRainbowPhase(String value, int offset) {
        try {
            float phase = Float.parseFloat(value);
            if (!Float.isFinite(phase)) {
                diagnostic("TEXT005", offset, "彩虹相位必须是有限小数", "使用 0.5 或 2");
                return 0f;
            }
            return phase;
        } catch (NumberFormatException error) {
            diagnostic("TEXT005", offset, "彩虹相位不是数字: " + value, "使用 0.5 或 2");
            return 0f;
        }
    }

    private int parsePositiveInt(String value, int offset) {
        try {
            int page = Integer.parseInt(value);
            if (page < 1) {
                diagnostic("TEXT005", offset, "change_page 必须是正整数", "从 1 开始");
                return -1;
            }
            return page;
        } catch (NumberFormatException error) {
            diagnostic("TEXT005", offset, "change_page 不是数字: " + value, "使用正整数");
            return -1;
        }
    }

    private void diagnostic(String code, int offset, String message, String suggestion) {
        int[] position = position(offset);
        diagnostics.add(new TextDiagnostic(code, position[0], position[1], message, suggestion));
    }

    /** 行号从 1 开始，列号按 UTF-16 偏移；模板通常很短，线性扫描足够。 */
    private int[] position(int offset) {
        int line = 1;
        int column = 1;
        for (int i = 0; i < Math.min(offset, raw.length()); i++) {
            if (raw.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        return new int[]{line, column};
    }

    private static String suggest(String name) {
        String best = TAG_SUGGESTIONS.get(0);
        int distance = Integer.MAX_VALUE;
        for (String candidate : TAG_SUGGESTIONS) {
            int current = levenshtein(name, candidate);
            if (current < distance) {
                distance = current;
                best = candidate;
            }
        }
        return best;
    }

    private static int levenshtein(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }

    private record Tag(String name, List<String> args) {
    }

    private record Frame(String name, Style previousStyle,
                         ParsedText.Gradient previousGradient, ParsedText.Rainbow previousRainbow) {
    }
}
