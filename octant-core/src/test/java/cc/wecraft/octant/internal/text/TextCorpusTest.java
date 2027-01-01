package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextDiagnostic;
import cc.wecraft.octant.api.text.TextException;
import cc.wecraft.octant.api.text.TextTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 200 条文本兼容语料回归（docs/14 §七 第二层）。
 *
 * <p>语料是 {@code src/test/resources/text-corpus.yml}：每条给出上下文、模板原文、期望纯文本与
 * 期望诊断码。成功用例同时断言纯文本一致；带诊断的用例在 permissive 下断言“诊断 + 纯文本”，
 * 在 strict 下断言 compile 抛出 {@link TextException} 且诊断码完全一致。</p>
 *
 * <p>测试只依赖纯 Java 解析器与 Adventure（无 Bukkit 服务端），属于 {@code gradlew test} 的一部分。</p>
 */
class TextCorpusTest {

    private static final int EXPECTED_CASES = 200;

    /** 语料条目；plain 为 null 表示该条只校验编译与诊断（keybind / translatable 节点的纯文本由 Adventure 决定）。 */
    record CorpusCase(String id, TextContext context, String input, String plain,
                      List<String> diagnostics, boolean permissive, boolean legacy) {

        @Override
        public String toString() {
            return id;
        }
    }

    static List<CorpusCase> cases() {
        try (InputStream stream = TextCorpusTest.class.getResourceAsStream("/text-corpus.yml")) {
            assertNotNull(stream, "classpath 缺少 /text-corpus.yml");
            List<Map<String, Object>> raw = new Yaml().load(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
            List<CorpusCase> cases = new ArrayList<>(raw.size());
            for (Map<String, Object> entry : raw) {
                cases.add(toCase(entry));
            }
            return cases;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    @SuppressWarnings("unchecked")
    private static CorpusCase toCase(Map<String, Object> entry) {
        String id = String.valueOf(entry.get("id"));
        TextContext context = TextContext.valueOf(String.valueOf(entry.get("context")));
        String input = entry.get("input") == null ? "" : String.valueOf(entry.get("input"));
        String plain = entry.containsKey("plain") ? String.valueOf(entry.get("plain")) : null;
        Object diagnosticsValue = entry.get("diagnostics");
        List<String> diagnostics = diagnosticsValue == null
                ? List.of()
                : ((List<Object>) diagnosticsValue).stream().map(String::valueOf).toList();
        boolean permissive = Boolean.TRUE.equals(entry.get("permissive"));
        boolean legacy = Boolean.TRUE.equals(entry.get("legacy"));
        return new CorpusCase(id, context, input, plain, diagnostics, permissive, legacy);
    }

    private static List<String> codes(List<TextDiagnostic> diagnostics) {
        return diagnostics.stream().map(TextDiagnostic::code).toList();
    }

    private static SimpleTextService service(boolean strict, boolean legacy) {
        // cacheSize=0：每条语料独立编译，断言不互相污染。
        return new SimpleTextService(new TextOptions(4096, 32, 0, strict, legacy));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void corpus(CorpusCase item) {
        SimpleTextService service = service(!item.permissive(), item.legacy());
        if (!item.permissive() && !item.diagnostics().isEmpty()) {
            TextException error = assertThrows(TextException.class,
                    () -> service.compile(item.input(), item.context()), item.id());
            assertEquals(item.diagnostics(), codes(error.diagnostics()),
                    item.id() + " strict 诊断码不一致: " + error.diagnostics());
            return;
        }
        TextTemplate template = service.compile(item.input(), item.context());
        assertEquals(item.diagnostics(), codes(template.diagnostics()), item.id() + " 诊断码不一致");
        if (item.plain() != null) {
            assertEquals(item.plain(), service.plain(template.render(Map.of())),
                    item.id() + " 纯文本不一致");
        }
    }

    @Test
    void corpusHasExactlyTwoHundredUniqueCases() {
        List<CorpusCase> all = cases();
        assertEquals(EXPECTED_CASES, all.size(), "语料条数必须保持 200 条");
        Set<String> ids = new HashSet<>();
        for (CorpusCase item : all) {
            assertTrue(ids.add(item.id()), "语料 id 重复: " + item.id());
        }
    }

    @Test
    void corpusCoversAllContextsAndModes() {
        List<CorpusCase> all = cases();
        Set<TextContext> contexts = EnumSet.noneOf(TextContext.class);
        long permissive = 0;
        long withDiagnostics = 0;
        long legacy = 0;
        long plainChecked = 0;
        for (CorpusCase item : all) {
            contexts.add(item.context());
            if (item.permissive()) {
                permissive++;
            }
            if (!item.diagnostics().isEmpty()) {
                withDiagnostics++;
            }
            if (item.legacy()) {
                legacy++;
            }
            if (item.plain() != null) {
                plainChecked++;
            }
        }
        assertEquals(EnumSet.allOf(TextContext.class), contexts, "四种上下文都必须被语料覆盖");
        assertTrue(permissive >= 30, "permissive 语料过少: " + permissive);
        assertTrue(withDiagnostics >= 60, "带诊断语料过少: " + withDiagnostics);
        assertEquals(13, legacy, "legacy 语料应为 13 条（另有 1 条 legacy 关闭对照）");
        assertEquals(EXPECTED_CASES - 4, plainChecked, "除 4 条 key/lang 语料外都应比对纯文本");
    }

    @Test
    void strictModeThrowsWithSameDiagnosticsAsPermissive() {
        for (CorpusCase item : cases()) {
            if (!item.permissive() || item.diagnostics().isEmpty()) {
                continue;
            }
            SimpleTextService strict = service(true, item.legacy());
            TextException error = assertThrows(TextException.class,
                    () -> strict.compile(item.input(), item.context()),
                    item.id() + " 在 strict=true 下应抛 TextException");
            assertEquals(item.diagnostics(), codes(error.diagnostics()),
                    item.id() + " strict 诊断码与 permissive 不一致");
        }
    }
}
