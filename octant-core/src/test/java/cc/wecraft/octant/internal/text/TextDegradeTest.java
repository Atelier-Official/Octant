package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextTemplate;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文本降级服务（{@link PlainTextService}）、占位符替换（{@link Placeholders}）与
 * 旧版颜色码转换（{@link LegacyCodes}）的纯 JVM 测试。
 */
class TextDegradeTest {

    private static final PlainTextService PLAIN = new PlainTextService();

    // ── PlainTextService：降级实现不解析标签 ──────────────────────────────────

    @Test
    void compileNormalisesNullRawAndNullContext() {
        TextTemplate template = PLAIN.compile(null, null);
        assertEquals("", template.raw());
        assertEquals(TextContext.UNTRUSTED, template.context());
        assertTrue(template.diagnostics().isEmpty());
        assertEquals("", PLAIN.plain(template.render(null)));
    }

    @Test
    void compileKeepsContext() {
        assertEquals(TextContext.SERVER, PLAIN.compile("x", TextContext.SERVER).context());
        assertEquals(TextContext.GUI, PLAIN.compile("x", TextContext.GUI).context());
    }

    @Test
    void renderStripsTagsAndSubstitutesPlaceholders() {
        Component component = PLAIN.render("<red>你好，{name}</red>", Map.of("name", "小明"), TextContext.SERVER);
        assertEquals("你好，小明", PLAIN.plain(component));
    }

    @Test
    void renderPlaceholderValueIsLiteralEvenWhenItLooksLikeATag() {
        Component component = PLAIN.render("<red>{name}</red>", Map.of("name", "<bold>坏人</bold>"), TextContext.SERVER);
        assertEquals("<bold>坏人</bold>", PLAIN.plain(component));
    }

    @Test
    void renderStripsTagsRegardlessOfContext() {
        // 降级模式没有语法层：任何上下文都只剥离 <...>，保留可见文字。
        assertEquals("标题", PLAIN.plain(PLAIN.render("<bold>标题</bold>", Map.of(), TextContext.UNTRUSTED)));
        assertEquals("按钮", PLAIN.plain(PLAIN.render("<click:run_command:'/x'>按钮</click>", Map.of(), TextContext.GUI)));
    }

    @Test
    void renderDoesNotConvertLegacyCodes() {
        assertEquals("&a绿色&r", PLAIN.plain(PLAIN.render("&a绿色&r", Map.of(), TextContext.SERVER)));
    }

    @Test
    void renderEmptyAndNull() {
        assertEquals("", PLAIN.plain(null));
        assertEquals("", PLAIN.plain(PLAIN.render(null, null, null)));
        assertEquals("", PLAIN.plain(PLAIN.render("", Map.of(), TextContext.SERVER)));
    }

    @Test
    void stripAndEscapeMatchDocExamples() {
        assertEquals("纯文本", PLAIN.strip("<red>纯文本</red>"));
        assertEquals("<red>", PLAIN.strip("\\<red>"));
        assertEquals("", PLAIN.strip(null));
        assertEquals("", PLAIN.escape(null));
        String original = "<red>a\\b</red>";
        String escaped = PLAIN.escape(original);
        // 所有 '<'（包括闭合标签里的）与反斜杠都会被转义
        assertEquals("\\<red>a\\\\b\\</red>", escaped);
    }

    // ── Placeholders ──────────────────────────────────────────────────────────

    @Test
    void placeholdersHandleEmptyInputs() {
        assertEquals("", Placeholders.apply(null, Map.of("a", "1")));
        assertEquals("", Placeholders.apply("", Map.of("a", "1")));
        assertEquals("{a} %a%", Placeholders.apply("{a} %a%", null));
        assertEquals("{a} %a%", Placeholders.apply("{a} %a%", Map.of()));
    }

    @Test
    void placeholdersReplaceBracedAndPercentForms() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("player", "小明");
        values.put("rank", "VIP");
        assertEquals("小明/VIP", Placeholders.apply("{player}/{rank}", values));
        assertEquals("小明/VIP", Placeholders.apply("%player%/%rank%", values));
        assertEquals("小明-VIP", Placeholders.apply("{player}-%rank%", values));
    }

    @Test
    void placeholdersKeepUnknownKeysAndBlankKeys() {
        Map<String, String> values = new HashMap<>();
        values.put("player", "小明");
        values.put(" ", "忽略");
        values.put(null, "忽略");
        assertEquals("小明 {other} { } 小明", Placeholders.apply("{player} {other} { } {player}", values));
    }

    @Test
    void placeholdersNullValueBecomesEmpty() {
        Map<String, String> values = new HashMap<>();
        values.put("vip", null);
        assertEquals("[]", Placeholders.apply("[{vip}]", values));
        assertEquals("[]", Placeholders.apply("[%vip%]", values));
    }

    @Test
    void placeholdersAreLiteralForDollarAndBackslash() {
        assertEquals("$1\\2", Placeholders.apply("{v}", Map.of("v", "$1\\2")));
        assertEquals("\\$\\", Placeholders.apply("%v%", Map.of("v", "\\$\\")));
    }

    // ── LegacyCodes ───────────────────────────────────────────────────────────

    @Test
    void legacyCodesMapAllColorAndDecorationCodes() {
        String[][] table = {
                {"0", "<black>"}, {"1", "<dark_blue>"}, {"2", "<dark_green>"}, {"3", "<dark_aqua>"},
                {"4", "<dark_red>"}, {"5", "<dark_purple>"}, {"6", "<gold>"}, {"7", "<gray>"},
                {"8", "<dark_gray>"}, {"9", "<blue>"}, {"a", "<green>"}, {"b", "<aqua>"},
                {"c", "<red>"}, {"d", "<light_purple>"}, {"e", "<yellow>"}, {"f", "<white>"},
                {"k", "<obfuscated>"}, {"l", "<bold>"}, {"m", "<strikethrough>"}, {"n", "<underlined>"},
                {"o", "<italic>"}, {"r", "<reset>"},
        };
        for (String[] row : table) {
            assertEquals(row[1], LegacyCodes.toTags("&" + row[0]), "&" + row[0]);
        }
        assertEquals("<green><bold>粗<reset>", LegacyCodes.toTags("&a&l粗&r"));
    }

    @Test
    void legacyCodesAreCaseInsensitive() {
        assertEquals("<green>", LegacyCodes.toTags("&A"));
        assertEquals("<reset>", LegacyCodes.toTags("&R"));
        assertEquals("<bold>", LegacyCodes.toTags("&L"));
    }

    @Test
    void legacyCodesLeaveUnknownTrailingAndHexAlone() {
        assertEquals("", LegacyCodes.toTags(null));
        assertEquals("", LegacyCodes.toTags(""));
        assertEquals("&z", LegacyCodes.toTags("&z"));
        assertEquals("&", LegacyCodes.toTags("&"));
        assertEquals("a&", LegacyCodes.toTags("a&"));
        assertEquals("&#ff0000", LegacyCodes.toTags("&#ff0000"));
        assertEquals("<green><green>", LegacyCodes.toTags("&a&A"));
    }

    @Test
    void legacyCodesOnlyConvertAmpersandPairs() {
        assertEquals("x<red>y<reset>z", LegacyCodes.toTags("x&cy&rz"));
        assertEquals("100% & 完成", LegacyCodes.toTags("100% & 完成"));
    }
}
