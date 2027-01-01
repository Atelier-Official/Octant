package cc.wecraft.octant.api.text;

import net.kyori.adventure.text.Component;

import java.util.List;
import java.util.Map;

/**
 * 已编译的文本模板。
 *
 * <p>模板只缓存标签结构，不缓存最终 Component；占位符每次渲染都作为纯文本
 * 插入，玩家名里的 {@code </red><click:...>} 不会被二次解析。实现可以缓存
 * 不可变 AST，但不得把调用方传入的值写回模板。</p>
 */
public interface TextTemplate {

    /** 原始模板字符串。 */
    String raw();

    /** 编译时使用的上下文。 */
    TextContext context();

    /** 本次编译的非致命诊断；strict=false 时可能非空。 */
    List<TextDiagnostic> diagnostics();

    /** 用占位符渲染；未知 key 保留 {@code {key}} 原样。 */
    Component render(Map<String, String> placeholders);
}
