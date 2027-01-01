package cc.wecraft.octant.api.ui;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * 一次性聊天输入服务。
 *
 * <p>请求后玩家的下一条聊天会作为输入被截获，不广播到服务器；超时、取消、
 * 退出分别以 {@link ChatInputResult.Reason} 返回。回调在主线程执行。</p>
 */
public interface ChatInputService {

    void request(UUID playerId, String prompt, Consumer<ChatInputResult> callback);

    /** 取消当前待输入；没有待输入返回 false。 */
    boolean cancel(UUID playerId);

    boolean pending(UUID playerId);

    /** 清空全部待输入，用于模块卸载。 */
    void closeAll();
}
