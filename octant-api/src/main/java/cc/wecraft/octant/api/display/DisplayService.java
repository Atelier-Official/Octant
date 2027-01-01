package cc.wecraft.octant.api.display;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 展示实体服务：文本、物品与飘字。
 *
 * <p>只负责在世界里创建、查询与回收展示实体，不发送聊天、不打开菜单、
 * 不播放动画。所有方法必须在 Bukkit 主线程调用；实体创建后由服务统一
 * 记录，模块关闭时全部回收，避免世界残留。</p>
 *
 * <p>文本按 {@link TextDisplaySpec#context()} 解析；{@code text} 模块关闭时
 * 退化纯文本，不影响创建。物品由业务先用 {@code ItemService} 构建，服务
 * 不解析 {@code ItemRef}。</p>
 */
public interface DisplayService {

    /**
     * 创建一条文本展示。
     *
     * @throws DisplayException 模块关闭、世界缺失、达到上限或服务端不支持
     */
    DisplayHandle text(TextDisplaySpec spec);

    /**
     * 创建一条物品展示。
     *
     * @throws DisplayException 模块关闭、世界缺失、达到上限或服务端不支持
     */
    DisplayHandle item(ItemDisplaySpec spec);

    /** 按句柄 ID 查询；不存在返回空。 */
    Optional<DisplayHandle> find(UUID handleId);

    /** 当前所有活跃句柄，按创建顺序。 */
    List<DisplayHandle> active();

    /** 移除指定句柄；不存在或已移除返回 {@code false}。 */
    boolean remove(UUID handleId);

    /** 回收本服务创建的全部展示，返回实际移除数量。 */
    int removeAll();

    /** 当前活跃数量。 */
    int size();
}
