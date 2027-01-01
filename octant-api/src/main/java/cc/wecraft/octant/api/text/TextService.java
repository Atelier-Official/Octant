package cc.wecraft.octant.api.text;

import net.kyori.adventure.text.Component;

import java.util.Map;

/**
 * 文本解析与渲染服务。
 *
 * <p>字符串语法是 Octant 自有子集（见文档 14），Component 仍是 Paper 自带的
 * Adventure 类型。服务不负责发送消息，只负责把字符串变成不可变 Component；
 * 这样聊天、物品名、菜单标题、日志可以共用同一套解析与安全策略。</p>
 *
 * <p>默认上下文为 {@link TextContext#UNTRUSTED}；任何来自玩家或外部输入的
 * 文本都必须显式使用它。调用方不得把渲染后的 Component 再转回字符串重新解析。</p>
 */
public interface TextService {

    /** 编译模板；语法错误抛 {@link TextException}。 */
    TextTemplate compile(String raw, TextContext context);

    /** 编译并渲染。 */
    Component render(String raw, Map<String, String> placeholders, TextContext context);

    /** 用空占位符渲染。 */
    default Component parse(String raw, TextContext context) {
        return render(raw, Map.of(), context);
    }

    /** 去掉全部样式与交互，供控制台/日志使用。 */
    String plain(Component component);

    /** 玩家输入清洗：输出去标签后的纯文本，不执行任何标签。 */
    String strip(String input);

    /** 把文本转成可安全显示的字面量（转义标签起始符与反斜杠）。 */
    String escape(String input);
}
