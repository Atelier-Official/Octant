package cc.wecraft.octant.api.command;

/**
 * 命令节点执行器。
 *
 * <p>抛 {@link CommandException} 表示“可以展示给执行者的业务错误”，核心会
 * 用主题里的 error 颜色输出；其他异常会被记录到控制台并统一显示为内部错误，
 * 避免把堆栈或敏感路径直接发给玩家。</p>
 */
@FunctionalInterface
public interface CommandHandler {

    void execute(CommandContext context);
}
