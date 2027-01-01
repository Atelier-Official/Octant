package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextDiagnostic;
import cc.wecraft.octant.api.text.TextException;
import cc.wecraft.octant.api.text.TextTemplate;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.KeybindComponent;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文本解析器的结构级语义测试：样式栈、渐变/彩虹取色、交互事件、键位/翻译节点、
 * 占位符注入安全、上下文隔离、缓存与上限。语料回归见 {@link TextCorpusTest}。
 */
class TextParserTest {

    private static SimpleTextService strict() {
        return new SimpleTextService(new TextOptions(4096, 32, 0, true, false));
    }

    private static SimpleTextService permissive() {
        return new SimpleTextService(new TextOptions(4096, 32, 0, false, false));
    }

    // ── 组件树辅助 ────────────────────────────────────────────────────────────

    /** 按文档顺序收集所有带文本内容的普通文本叶子（不把换行等空文本算进去）。 */
    private static List<Component> leaves(Component root) {
        List<Component> out = new ArrayList<>();
        collectLeaves(root, out);
        return out;
    }

    private static void collectLeaves(Component component, List<Component> out) {
        if (component instanceof TextComponent text && !text.content().isEmpty()) {
            out.add(component);
        }
        for (Component child : component.children()) {
            collectLeaves(child, out);
        }
    }

    private static <T extends Component> T find(Component root, Class<T> type) {
        if (type.isInstance(root)) {
            return type.cast(root);
        }
        for (Component child : root.children()) {
            T found = find(child, type);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static List<String> diagnosticCodes(TextException error) {
        return error.diagnostics().stream().map(TextDiagnostic::code).toList();
    }

    // ── 颜色 ──────────────────────────────────────────────────────────────────

    @Test
    void namedColorAppliesToText() {
        Component rendered = strict().render("<red>红</red>", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(1, leaves.size());
        assertEquals("红", ((TextComponent) leaves.get(0)).content());
        assertEquals(NamedTextColor.RED, leaves.get(0).color());
    }

    @Test
    void hexColorsSixDigitThreeDigitAndUpperCase() {
        SimpleTextService service = strict();

        Component six = service.render("<#123456>a</#123456>", Map.of(), TextContext.SERVER);
        assertEquals(TextColor.color(0x123456), leaves(six).get(0).color());

        Component three = service.render("<#f0a>b</#f0a>", Map.of(), TextContext.SERVER);
        assertEquals(TextColor.color(0xff00aa), leaves(three).get(0).color());

        Component upper = service.render("<#FF00FF>c</#FF00FF>", Map.of(), TextContext.SERVER);
        assertEquals(TextColor.color(0xFF00FF), leaves(upper).get(0).color());
    }

    @Test
    void colorTagWithNamedAndZeroXArguments() {
        SimpleTextService service = strict();

        Component named = service.render("<color:dark-blue>x</color>", Map.of(), TextContext.SERVER);
        assertEquals(NamedTextColor.DARK_BLUE, leaves(named).get(0).color());

        Component zeroX = service.render("<color:0x0000ff>y</color>", Map.of(), TextContext.SERVER);
        assertEquals(TextColor.color(0x0000ff), leaves(zeroX).get(0).color());
    }

    // ── 装饰与样式栈 ──────────────────────────────────────────────────────────

    @Test
    void decorationAliasesSetCorrespondingFlags() {
        SimpleTextService service = strict();
        assertDecoration("<bold>a</bold>", TextDecoration.BOLD);
        assertDecoration("<b>a</b>", TextDecoration.BOLD);
        assertDecoration("<italic>a</italic>", TextDecoration.ITALIC);
        assertDecoration("<i>a</i>", TextDecoration.ITALIC);
        assertDecoration("<underlined>a</underlined>", TextDecoration.UNDERLINED);
        assertDecoration("<u>a</u>", TextDecoration.UNDERLINED);
        assertDecoration("<strikethrough>a</strikethrough>", TextDecoration.STRIKETHROUGH);
        assertDecoration("<st>a</st>", TextDecoration.STRIKETHROUGH);
        assertDecoration("<obfuscated>a</obfuscated>", TextDecoration.OBFUSCATED);
        assertDecoration("<obf>a</obf>", TextDecoration.OBFUSCATED);
        Component plain = service.render("a", Map.of(), TextContext.SERVER);
        assertEquals(TextDecoration.State.NOT_SET, leaves(plain).get(0).decoration(TextDecoration.BOLD));
    }

    private static void assertDecoration(String input, TextDecoration decoration) {
        Component rendered = strict().render(input, Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(1, leaves.size(), input);
        assertEquals(TextDecoration.State.TRUE, leaves.get(0).decoration(decoration), input);
    }

    @Test
    void innerStyleInheritsOuterDecorationAndKeepsInnerColor() {
        Component rendered = strict().render("<bold>a<red>b</red>c</bold>", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(3, leaves.size());

        assertEquals(TextDecoration.State.TRUE, leaves.get(0).decoration(TextDecoration.BOLD));
        assertNull(leaves.get(0).color());

        assertEquals(TextDecoration.State.TRUE, leaves.get(1).decoration(TextDecoration.BOLD));
        assertEquals(NamedTextColor.RED, leaves.get(1).color());

        assertEquals(TextDecoration.State.TRUE, leaves.get(2).decoration(TextDecoration.BOLD));
        assertNull(leaves.get(2).color());
    }

    @Test
    void resetClearsStyleAndOpenFrames() {
        Component rendered = strict().render("<red>a<reset>b", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(2, leaves.size());
        assertEquals(NamedTextColor.RED, leaves.get(0).color());
        assertNull(leaves.get(1).color());
        assertEquals(TextDecoration.State.NOT_SET, leaves.get(1).decoration(TextDecoration.BOLD));
    }

    @Test
    void bangCloseEndsDecorationLikeClosingTag() {
        Component rendered = strict().render("<bold>a<!bold>b", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(2, leaves.size());
        assertEquals(TextDecoration.State.TRUE, leaves.get(0).decoration(TextDecoration.BOLD));
        assertEquals(TextDecoration.State.NOT_SET, leaves.get(1).decoration(TextDecoration.BOLD));
    }

    @Test
    void closingOuterTagPopsUnclosedInnerFramesToo() {
        Component rendered = strict().render("<bold><red>a</bold>b", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(2, leaves.size());
        assertEquals(NamedTextColor.RED, leaves.get(0).color());
        assertEquals(TextDecoration.State.TRUE, leaves.get(0).decoration(TextDecoration.BOLD));
        assertNull(leaves.get(1).color());
        assertEquals(TextDecoration.State.NOT_SET, leaves.get(1).decoration(TextDecoration.BOLD));
    }

    @Test
    void wrongClosingTagIsDiagnosedAndKeepsOpenFrame() {
        TextException error = assertThrows(TextException.class,
                () -> strict().compile("<red>a</bold>b", TextContext.SERVER));
        assertEquals(List.of("TEXT001", "TEXT001"), diagnosticCodes(error));
        assertTrue(error.diagnostics().get(0).message().contains("bold"));
        assertTrue(error.diagnostics().get(1).message().contains("red"));
    }

    // ── 渐变与彩虹 ────────────────────────────────────────────────────────────

    @Test
    void gradientInterpolatesFromFirstToLastColor() {
        Component rendered = strict().render(
                "<gradient:#000000:#ffffff>abc</gradient>", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(3, leaves.size());
        assertEquals("a", ((TextComponent) leaves.get(0)).content());
        assertEquals(TextColor.color(0x000000), leaves.get(0).color());
        assertEquals(TextColor.color(0x808080), leaves.get(1).color());
        assertEquals(TextColor.color(0xffffff), leaves.get(2).color());
    }

    @Test
    void gradientPhaseShiftsProgressByQuarterOfRange() {
        Component rendered = strict().render(
                "<gradient:#000000:#ffffff:1>ab</gradient>", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(2, leaves.size());
        // index 0: progress 0 + phase 1 * 0.25 = 0.25 → round(255 * 0.25) = 64 → 0x404040
        assertEquals(TextColor.color(0x404040), leaves.get(0).color());
        // index 1: progress 1 → clamp 到 1 → 纯白
        assertEquals(TextColor.color(0xffffff), leaves.get(1).color());
    }

    @Test
    void threeColorGradientHitsMiddleColorAtCenter() {
        Component rendered = strict().render(
                "<gradient:red:green:blue>abc</gradient>", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(3, leaves.size());
        assertEquals(NamedTextColor.RED, leaves.get(0).color());
        assertEquals(NamedTextColor.GREEN, leaves.get(1).color());
        assertEquals(NamedTextColor.BLUE, leaves.get(2).color());
    }

    @Test
    void rainbowAdvancesHuePerCodePointAndReversesWithBang() {
        SimpleTextService service = strict();
        List<Component> forward = leaves(service.render("<rainbow>ab</rainbow>", Map.of(), TextContext.SERVER));
        List<Component> reversed = leaves(service.render("<rainbow:!>ab</rainbow>", Map.of(), TextContext.SERVER));
        assertEquals(2, forward.size());
        assertEquals(2, reversed.size());
        // 第一字同为 hue=0 → HSB(0, 0.85, 1) = (255, 38, 38)
        assertEquals(TextColor.color(255, 38, 38), forward.get(0).color());
        assertEquals(TextColor.color(255, 38, 38), reversed.get(0).color());
        // 正向第二字 hue=1/24 → (255, 92, 38)；反向第二字 hue=-1/24 → (255, 38, 92)
        assertEquals(TextColor.color(255, 92, 38), forward.get(1).color());
        assertEquals(TextColor.color(255, 38, 92), reversed.get(1).color());
        assertNotEquals(forward.get(1).color(), reversed.get(1).color());
    }

    // ── 交互 / 键位 / 翻译 / 字体 / 换行 ─────────────────────────────────────

    @Test
    void clickRunCommandAndSuggestCommandEvents() {
        SimpleTextService service = strict();
        Component run = service.render("<click:run_command:'/spawn'>回城</click>", Map.of(), TextContext.SERVER);
        ClickEvent runEvent = leaves(run).get(0).clickEvent();
        assertNotNull(runEvent);
        assertEquals(ClickEvent.Action.RUN_COMMAND, runEvent.action());
        assertEquals("/spawn", runEvent.value());

        Component suggest = service.render("<click:suggest_command:'/msg 小明 你好'>私聊</click>",
                Map.of(), TextContext.SERVER);
        ClickEvent suggestEvent = leaves(suggest).get(0).clickEvent();
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, suggestEvent.action());
        assertEquals("/msg 小明 你好", suggestEvent.value());
    }

    @Test
    void clickOpenUrlCopyAndChangePageEvents() {
        SimpleTextService service = strict();
        ClickEvent url = leaves(service.render("<click:open_url:'https://example.com/wiki'>官网</click>",
                Map.of(), TextContext.SERVER)).get(0).clickEvent();
        assertEquals(ClickEvent.Action.OPEN_URL, url.action());
        assertEquals("https://example.com/wiki", url.value());

        ClickEvent copy = leaves(service.render("<click:copy_to_clipboard:'copyme'>复制</click>",
                Map.of(), TextContext.SERVER)).get(0).clickEvent();
        assertEquals(ClickEvent.Action.COPY_TO_CLIPBOARD, copy.action());
        assertEquals("copyme", copy.value());

        ClickEvent page = leaves(service.render("<click:change_page:2>第二页</click>",
                Map.of(), TextContext.SERVER)).get(0).clickEvent();
        assertEquals(ClickEvent.Action.CHANGE_PAGE, page.action());
        assertEquals("2", page.value());
    }

    @Test
    void hoverShowTextCarriesTextComponent() {
        Component rendered = strict().render("<hover:show_text:'点击回主城'>回城</hover>", Map.of(), TextContext.SERVER);
        HoverEvent<?> hover = leaves(rendered).get(0).hoverEvent();
        assertNotNull(hover);
        assertEquals(HoverEvent.Action.SHOW_TEXT, hover.action());
        assertEquals(Component.text("点击回主城"), hover.value());
    }

    @Test
    void fontTagAcceptsColonSeparatedKey() {
        Component rendered = strict().render("<font:minecraft:default>字体</font>", Map.of(), TextContext.SERVER);
        assertEquals(Key.key("minecraft", "default"), leaves(rendered).get(0).font());
    }

    @Test
    void keybindTagProducesKeybindComponent() {
        Component rendered = strict().render("<red><key:key.jump></red>", Map.of(), TextContext.SERVER);
        KeybindComponent keybind = find(rendered, KeybindComponent.class);
        assertNotNull(keybind);
        assertEquals("key.jump", keybind.keybind());
        assertEquals(NamedTextColor.RED, keybind.color());
    }

    @Test
    void langTagProducesTranslatableComponent() {
        Component rendered = strict().render("<lang:block.minecraft.stone>", Map.of(), TextContext.SERVER);
        TranslatableComponent translatable = find(rendered, TranslatableComponent.class);
        assertNotNull(translatable);
        assertEquals("block.minecraft.stone", translatable.key());
    }

    @Test
    void newlineAndBrBecomeLineBreaks() {
        SimpleTextService service = strict();
        assertEquals("a\nb", service.plain(service.render("a<newline>b", Map.of(), TextContext.SERVER)));
        assertEquals("a\nb", service.plain(service.render("a<br>b", Map.of(), TextContext.SERVER)));
        assertEquals("\n", service.plain(service.render("<newline>", Map.of(), TextContext.SERVER)));
    }

    // ── 占位符注入安全 ────────────────────────────────────────────────────────

    @Test
    void placeholderValueIsNeverParsedAsTags() {
        SimpleTextService service = strict();
        String attack = "</red><click:run_command:'/op me'>";
        Component rendered = service.render("<red>你好，{player}</red>", Map.of("player", attack), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(1, leaves.size());
        assertEquals("你好，" + attack, ((TextComponent) leaves.get(0)).content());
        assertEquals(NamedTextColor.RED, leaves.get(0).color());
        assertNull(leaves.get(0).clickEvent(), "占位符里的 click 标签不得变成真实交互事件");
        assertEquals("你好，" + attack, service.plain(rendered));
    }

    @Test
    void placeholderFormsUnknownKeysAndNullValues() {
        SimpleTextService service = strict();
        Component rendered = service.render("<red>%papi_var% 与 {known} 与 {missing}</red>",
                new java.util.LinkedHashMap<>(Map.of("papi_var", "A", "known", "B")), TextContext.SERVER);
        assertEquals("A 与 B 与 {missing}", service.plain(rendered));

        Map<String, String> nullValue = new java.util.HashMap<>();
        nullValue.put("known", null);
        Component emptied = service.render("{known}尾", nullValue, TextContext.SERVER);
        assertEquals("尾", service.plain(emptied));
    }

    @Test
    void placeholderValueWithDollarAndBackslashIsLiteral() {
        SimpleTextService service = strict();
        Component rendered = service.render("{v}", Map.of("v", "$1\\2$"), TextContext.SERVER);
        assertEquals("$1\\2$", service.plain(rendered));
    }

    @Test
    void untrustedContextKeepsTagsAsLiteralText() {
        SimpleTextService service = strict();
        TextTemplate template = service.compile("<red>{name}</red>", TextContext.UNTRUSTED);
        assertEquals(TextContext.UNTRUSTED, template.context());
        assertTrue(template.diagnostics().isEmpty());
        Component rendered = template.render(Map.of("name", "<b>x</b>"));
        assertEquals("<red><b>x</b></red>", service.plain(rendered));
        assertEquals(1, leaves(rendered).size());
        assertNull(leaves(rendered).get(0).color());
    }

    // ── 诊断、上限与缓存 ──────────────────────────────────────────────────────

    @Test
    void unknownTagStrictThrowsWithSuggestion() {
        TextException error = assertThrows(TextException.class,
                () -> strict().compile("<foo>bar", TextContext.SERVER));
        assertEquals(List.of("TEXT002"), diagnosticCodes(error));
        TextDiagnostic diagnostic = error.diagnostics().get(0);
        assertTrue(diagnostic.message().contains("未知标签: foo"), diagnostic.message());
        assertFalse(diagnostic.suggestion().isBlank(), "未知标签应给出最接近的合法标签");
        assertEquals(1, diagnostic.line());
        assertEquals(1, diagnostic.column());
        assertEquals(diagnostic.format(), error.summary());
    }

    @Test
    void unknownTagPermissiveKeepsLiteralAndRecordsDiagnostic() {
        TextTemplate template = permissive().compile("<foo>bar", TextContext.SERVER);
        assertEquals(List.of("TEXT002"), template.diagnostics().stream().map(TextDiagnostic::code).toList());
        assertEquals("<foo>bar", permissive().plain(template.render(Map.of())));
    }

    @Test
    void guiContextRejectsClickAndHoverWithText010() {
        TextTemplate template = permissive().compile("<click:run_command:'/x'>按钮", TextContext.GUI);
        assertEquals(List.of("TEXT010"), template.diagnostics().stream().map(TextDiagnostic::code).toList());
        Component rendered = template.render(Map.of());
        assertEquals("按钮", permissive().plain(rendered));
        assertNull(leaves(rendered).get(0).clickEvent());
    }

    @Test
    void depthLimitAllowsUpToMaxDepthAndDiagnosesNextOpen() {
        SimpleTextService strict = new SimpleTextService(new TextOptions(4096, 4, 0, true, false));
        TextTemplate ok = strict.compile("<b><i><u><st>x</st></u></i></b>", TextContext.SERVER);
        assertTrue(ok.diagnostics().isEmpty());
        assertEquals("x", strict.plain(ok.render(Map.of())));

        TextException error = assertThrows(TextException.class,
                () -> strict.compile("<b><i><u><st><obf>x", TextContext.SERVER));
        assertEquals("TEXT006", error.diagnostics().get(0).code());
        // 第 5 层被拒后没有入栈，后面 4 层未闭合各产生一条 TEXT001
        assertEquals(List.of("TEXT006", "TEXT001", "TEXT001", "TEXT001", "TEXT001"), diagnosticCodes(error));

        SimpleTextService permissive = new SimpleTextService(new TextOptions(4096, 4, 0, false, false));
        TextTemplate degraded = permissive.compile("<b><i><u><st><obf>x", TextContext.SERVER);
        assertEquals("TEXT006", degraded.diagnostics().get(0).code());
        assertEquals("x", permissive.plain(degraded.render(Map.of())));
    }

    @Test
    void maxLengthRejectsOverlongTemplateWithText007() {
        SimpleTextService service = new SimpleTextService(new TextOptions(256, 32, 0, true, false));
        assertEquals(256, service.compile("a".repeat(256), TextContext.SERVER).raw().length());
        TextException error = assertThrows(TextException.class,
                () -> service.compile("a".repeat(257), TextContext.SERVER));
        assertEquals(List.of("TEXT007"), diagnosticCodes(error));
        assertEquals(1, error.diagnostics().get(0).line());
        assertEquals(1, error.diagnostics().get(0).column());
    }

    @Test
    void textOptionsClampToSafeMinimums() {
        TextOptions clamped = new TextOptions(10, 1, -5, true, false);
        assertEquals(256, clamped.maxLength());
        assertEquals(4, clamped.maxDepth());
        assertEquals(0, clamped.cacheSize());
    }

    @Test
    void nullRawAndNullContextFallBackToUntrustedEmptyTemplate() {
        SimpleTextService service = strict();
        TextTemplate template = service.compile(null, null);
        assertEquals(TextContext.UNTRUSTED, template.context());
        assertEquals("", template.raw());
        assertEquals("", service.plain(template.render(null)));
    }

    @Test
    void cacheReturnsSameTemplateForSameInputAndContext() {
        SimpleTextService service = new SimpleTextService(new TextOptions(4096, 32, 8, true, false));
        TextTemplate first = service.compile("<red>a{name}</red>", TextContext.SERVER);
        TextTemplate second = service.compile("<red>a{name}</red>", TextContext.SERVER);
        assertSame(first, second);
        assertNotSame(first, service.compile("<red>a{name}</red>", TextContext.GUI));
        assertNotSame(first, service.compile("<red>a{name}</red>", TextContext.UNTRUSTED));
    }

    @Test
    void cacheDisabledReturnsFreshTemplateEachTime() {
        SimpleTextService service = strict();
        assertNotSame(service.compile("<red>a</red>", TextContext.SERVER),
                service.compile("<red>a</red>", TextContext.SERVER));
    }

    @Test
    void legacyCodesConvertAmpersandStylesWhenEnabled() {
        SimpleTextService legacy = new SimpleTextService(new TextOptions(4096, 32, 0, true, true));
        Component rendered = legacy.render("&a绿&l粗&r普通", Map.of(), TextContext.SERVER);
        List<Component> leaves = leaves(rendered);
        assertEquals(3, leaves.size());
        assertEquals("绿", ((TextComponent) leaves.get(0)).content());
        assertEquals(NamedTextColor.GREEN, leaves.get(0).color());
        assertEquals(TextDecoration.State.NOT_SET, leaves.get(0).decoration(TextDecoration.BOLD));
        assertEquals("粗", ((TextComponent) leaves.get(1)).content());
        assertEquals(NamedTextColor.GREEN, leaves.get(1).color());
        assertEquals(TextDecoration.State.TRUE, leaves.get(1).decoration(TextDecoration.BOLD));
        assertEquals("普通", ((TextComponent) leaves.get(2)).content());
        assertNull(leaves.get(2).color());
    }

    @Test
    void stripRemovesTagsButKeepsEscapedOnes() {
        SimpleTextService service = strict();
        assertEquals("ab", service.strip("<red>a</red><bold>b</bold>"));
        assertEquals("<red>x", service.strip("\\<red>x"));
        assertEquals("", service.strip(null));
        assertEquals("", service.strip(""));
        assertEquals("a  c", service.strip("a < b > c"));
    }

    @Test
    void escapeProducesTemplateThatRendersBackLiterally() {
        SimpleTextService service = strict();
        String original = "<red>a\\b";
        String escaped = service.escape(original);
        assertEquals("\\<red>a\\\\b", escaped);
        assertEquals(original, service.plain(service.render(escaped, Map.of(), TextContext.SERVER)));
        assertEquals("", service.escape(null));
    }

    @Test
    void plainSerializesWithoutStylesAndHandlesNull() {
        SimpleTextService service = strict();
        assertEquals("", service.plain(null));
        assertEquals("红粗", service.plain(service.render("<red>红<b>粗</b></red>", Map.of(), TextContext.SERVER)));
    }

    @Test
    void parseUsesEmptyPlaceholders() {
        SimpleTextService service = strict();
        assertEquals("你好 {name}", service.plain(service.parse("你好 {name}", TextContext.SERVER)));
    }

    @Test
    void multiLineDiagnosticReportsLineAndColumn() {
        TextException error = assertThrows(TextException.class,
                () -> strict().compile("第一行\n第二行<foo>", TextContext.SERVER));
        TextDiagnostic diagnostic = error.diagnostics().get(0);
        assertEquals("TEXT002", diagnostic.code());
        assertEquals(2, diagnostic.line());
        assertEquals(4, diagnostic.column(), "第二行 `第二行` 占 3 个 UTF-16 字符，`<` 在第 4 列");
        assertInstanceOf(String.class, diagnostic.message());
    }
}
