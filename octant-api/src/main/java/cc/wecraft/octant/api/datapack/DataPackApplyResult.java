package cc.wecraft.octant.api.datapack;

import java.util.Objects;

/**
 * 安装/应用结果。
 *
 * <p>失败不抛异常，调用方通过 {@link #status()} 判断是否需要重启或修正包内容。
 * {@link #message()} 用于命令输出与诊断日志，不保证面向玩家可读。</p>
 */
public record DataPackApplyResult(DataPackStatus status, String message) {

    public DataPackApplyResult {
        status = Objects.requireNonNull(status, "status");
        message = Objects.requireNonNullElse(message, "");
    }

    public boolean successful() {
        return status != DataPackStatus.FAILED;
    }
}
