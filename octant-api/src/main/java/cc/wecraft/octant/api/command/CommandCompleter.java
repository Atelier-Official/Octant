package cc.wecraft.octant.api.command;

import java.util.List;

/**
 * 参数补全器。
 *
 * <p>{@code context.args()} 已经包含当前正在输入的最后一个片段；{@code input}
 * 是同一个片段，单独传一次是为了让“只按前缀过滤”的实现少写一次 get。
 * 返回 null 与返回空列表等价，核心不会再追加隐式候选。</p>
 */
@FunctionalInterface
public interface CommandCompleter {

    List<String> complete(CommandContext context, String input);
}
