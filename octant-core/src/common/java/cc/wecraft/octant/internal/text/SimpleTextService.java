package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextDiagnostic;
import cc.wecraft.octant.api.text.TextException;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.text.TextTemplate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * text 模块的正常实现。
 *
 * <p>编译阶段做长度/嵌套/上下文校验并缓存 AST；渲染阶段只替换占位符。
 * UNTRUSTED 上下文完全不进入 TextParser，直接走纯文本模板，这是安全边界，
 * 不是性能优化。</p>
 */
public final class SimpleTextService implements TextService {

    private static final Pattern TAGS = Pattern.compile("<[^<>]*>");

    private final TextOptions options;
    private final Map<String, TextTemplate> cache;

    public SimpleTextService(TextOptions options) {
        this.options = options;
        this.cache = new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, TextTemplate> eldest) {
                return size() > SimpleTextService.this.options.cacheSize();
            }
        };
    }

    @Override
    public TextTemplate compile(String raw, TextContext context) {
        String value = raw == null ? "" : raw;
        TextContext actual = context == null ? TextContext.UNTRUSTED : context;
        if (value.length() > options.maxLength()) {
            throw new TextException("文本模板超过长度上限",
                    List.of(new TextDiagnostic("TEXT007", 1, 1,
                            "模板长度 " + value.length() + " 超过上限 " + options.maxLength(),
                            "拆分模板或提高 max-length")));
        }
        if (actual == TextContext.UNTRUSTED) {
            return new PlainTemplate(value, actual);
        }

        String source = options.legacyCodes() ? LegacyCodes.toTags(value) : value;
        String key = actual.name() + '\u0000' + source;
        if (options.cacheSize() > 0) {
            synchronized (cache) {
                TextTemplate cached = cache.get(key);
                if (cached != null) {
                    return cached;
                }
            }
        }

        ParsedText parsed = new TextParser(source, actual, options.maxDepth(), !options.strict()).parse();
        if (options.strict() && !parsed.diagnostics().isEmpty()) {
            throw new TextException("文本模板编译失败: " + parsed.diagnostics().get(0).format(),
                    parsed.diagnostics());
        }
        if (options.cacheSize() > 0) {
            synchronized (cache) {
                cache.put(key, parsed);
            }
        }
        return parsed;
    }

    @Override
    public Component render(String raw, Map<String, String> placeholders, TextContext context) {
        return compile(raw, context).render(placeholders);
    }

    @Override
    public String plain(Component component) {
        return component == null ? "" : PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Override
    public String strip(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        // strip 是“把玩家输入变纯文本”的兜底，不是完整解析器；先保护转义的
        // \<，再去掉形如 <tag> 的片段，不执行标签、不解析占位符。
        String protectedInput = input.replace("\\<", "\u0000");
        return TAGS.matcher(protectedInput).replaceAll("").replace("\u0000", "<");
    }

    @Override
    public String escape(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\\", "\\\\").replace("<", "\\<");
    }

    /** UNTRUSTED 模板：只保留纯文本与占位符。 */
    private static final class PlainTemplate implements TextTemplate {

        private final String raw;
        private final TextContext context;

        private PlainTemplate(String raw, TextContext context) {
            this.raw = raw;
            this.context = context;
        }

        @Override
        public String raw() {
            return raw;
        }

        @Override
        public TextContext context() {
            return context;
        }

        @Override
        public List<TextDiagnostic> diagnostics() {
            return List.of();
        }

        @Override
        public Component render(Map<String, String> placeholders) {
            return Component.text(Placeholders.apply(raw, placeholders));
        }
    }
}
