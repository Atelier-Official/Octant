package cc.wecraft.octant.internal.text;

import cc.wecraft.octant.api.text.TextContext;
import cc.wecraft.octant.api.text.TextDiagnostic;
import cc.wecraft.octant.api.text.TextTemplate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 解析结果与不可变节点。
 *
 * <p>节点保存“原始文本 + 样式 + 渐变状态”，不保存最终 Component；这样占位符
 * 在每次渲染时才以纯文本插入，模板本身可以安全缓存。渐变/彩虹按节点内码点
 * 计算，节点之间不共享相位，P1 不追求跨标签的连续渐变。</p>
 */
final class ParsedText implements TextTemplate {

    private final String raw;
    private final TextContext context;
    private final List<Node> nodes;
    private final List<TextDiagnostic> diagnostics;

    ParsedText(String raw, TextContext context, List<Node> nodes, List<TextDiagnostic> diagnostics) {
        this.raw = raw;
        this.context = context;
        this.nodes = List.copyOf(nodes);
        this.diagnostics = List.copyOf(diagnostics);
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
        return diagnostics;
    }

    @Override
    public Component render(Map<String, String> placeholders) {
        List<Component> rendered = new ArrayList<>(nodes.size());
        for (Node node : nodes) {
            Component component = node.render(placeholders);
            if (component != null) {
                rendered.add(component);
            }
        }
        return Component.textOfChildren(rendered.toArray(Component[]::new));
    }

    /** 一个渲染节点；实现必须不可变或只读。 */
    interface Node {
        Component render(Map<String, String> placeholders);
    }

    /** 纯文本节点；占位符在渲染时替换。 */
    static final class PlainNode implements Node {

        private final String raw;
        private final Style style;
        private final Gradient gradient;
        private final Rainbow rainbow;

        PlainNode(String raw, Style style, Gradient gradient, Rainbow rainbow) {
            this.raw = raw;
            this.style = style;
            this.gradient = gradient;
            this.rainbow = rainbow;
        }

        @Override
        public Component render(Map<String, String> placeholders) {
            String value = Placeholders.apply(raw, placeholders);
            if (value.isEmpty()) {
                return Component.empty();
            }
            if (gradient == null && rainbow == null) {
                return Component.text(value, style);
            }
            List<Component> chars = new ArrayList<>();
            int index = 0;
            int length = value.codePointCount(0, value.length());
            for (int offset = 0; offset < value.length(); ) {
                int codePoint = value.codePointAt(offset);
                String piece = new String(Character.toChars(codePoint));
                TextColor color = gradient != null
                        ? gradient.at(index, length)
                        : rainbow.at(index);
                chars.add(Component.text(piece, style.color(color)));
                index++;
                offset += Character.charCount(codePoint);
            }
            return Component.textOfChildren(chars.toArray(Component[]::new));
        }
    }

    /** 已经是 Component 的节点（keybind/translatable），不接受占位符。 */
    static final class FixedNode implements Node {

        private final Component component;

        FixedNode(Component component) {
            this.component = component;
        }

        @Override
        public Component render(Map<String, String> placeholders) {
            return component;
        }
    }

    /** 换行节点。 */
    static final class BreakNode implements Node {

        @Override
        public Component render(Map<String, String> placeholders) {
            return Component.newline();
        }
    }

    /** 两色或多色渐变；位置为节点内码点序号。 */
    static final class Gradient {

        private final List<TextColor> colors;
        private final float phase;

        Gradient(List<TextColor> colors, float phase) {
            this.colors = List.copyOf(colors);
            this.phase = Math.max(0f, Math.min(1f, phase));
        }

        TextColor at(int index, int length) {
            if (colors.size() == 1) {
                return colors.get(0);
            }
            float progress = length <= 1 ? 0f : index / (float) (length - 1);
            // phase 只做轻微偏移，不改变颜色顺序；0 和 1 都落在端点。
            progress = Math.max(0f, Math.min(1f, progress + phase * 0.25f));
            float global = progress * (colors.size() - 1);
            int segment = Math.min(colors.size() - 2, (int) global);
            return lerp(colors.get(segment), colors.get(segment + 1), global - segment);
        }

        private static TextColor lerp(TextColor from, TextColor to, float t) {
            int r = Math.round(from.red() + (to.red() - from.red()) * t);
            int g = Math.round(from.green() + (to.green() - from.green()) * t);
            int b = Math.round(from.blue() + (to.blue() - from.blue()) * t);
            return TextColor.color(r, g, b);
        }
    }

    /** 彩虹：相位按码点推进，反向时 hue 递减。 */
    static final class Rainbow {

        private final float phase;
        private final boolean reversed;

        Rainbow(float phase, boolean reversed) {
            this.phase = phase;
            this.reversed = reversed;
        }

        TextColor at(int index) {
            float hue = (phase + (reversed ? -1 : 1) * index / 24f) % 1f;
            if (hue < 0) {
                hue += 1f;
            }
            int rgb = java.awt.Color.HSBtoRGB(hue, 0.85f, 1f);
            return TextColor.color(rgb);
        }
    }
}
