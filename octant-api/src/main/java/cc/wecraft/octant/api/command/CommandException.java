package cc.wecraft.octant.api.command;

/**
 * 可预期的命令错误。
 *
 * <p>与 {@link IllegalArgumentException} 这类编程错误区分开：本异常的消息会
 * 直接展示给执行者，所以不要放内部类名、文件路径或 SQL。真正的调试细节写日志。</p>
 */
public final class CommandException extends RuntimeException {

    public CommandException(String message) {
        super(message);
    }

    public CommandException(String message, Throwable cause) {
        super(message, cause);
    }
}
