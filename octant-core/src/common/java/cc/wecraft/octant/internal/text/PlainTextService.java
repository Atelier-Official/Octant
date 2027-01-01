package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextDiagnostic;
import cc.wecraft.octant.api.text.TextService;
import cc.wecraft.octant.api.text.TextTemplate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * text 模块关闭时的纯文本降级实现。
 *
 * <p>它不解析任何标签，也不依赖 MiniMessage；所有上下文都退化为纯文本。
 * 这样 UI/Display 等下游仍能通过 {@code TextService} 渲染，不会因为 text
 * 模块被关掉就整个链路失败。</p>
 *
 * <p>strip 仍会做最小清洗：去掉 {@code <...>}，反斜杠转义的标签保留字面量。
 * 这不是完整的语法解析，只是“玩家输入不执行标签”的保险层。</p>
 */
public final class PlainTextService implements TextService {

    private static final Pattern TAGS = Pattern.compile("<[^<>]*>");

    @Override
    public TextTemplate compile(String raw, TextContext context) {
        String value = raw == null ? "" : raw;
        return new Template(value, context == null ? TextContext.UNTRUSTED : context);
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
        return stripTags(input);
    }

    private static String stripTags(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        // 先保护转义的 \<，避免它被下面的标签正则当成真实标签删掉。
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

    /** 纯文本模板：仍支持 {key} / %key% 占位符的纯文本替换。 */
    private static final class Template implements TextTemplate {

        private final String raw;
        private final TextContext context;

        private Template(String raw, TextContext context) {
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
            // 先剥离模板里的标签，再插入占位符值。占位符值本身是运行期纯文本，
            // 不应被当作模板语法；这样玩家名里的 <...> 会按字面显示，但不会执行。
            return Component.text(Placeholders.apply(stripTags(raw), placeholders));
        }
    }
}
