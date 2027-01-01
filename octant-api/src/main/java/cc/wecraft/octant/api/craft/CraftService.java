package cc.wecraft.octant.api.craft;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 炼制事务服务。
 *
 * <p>调用约定：{@code quote → start → 自动/手动 complete}；{@code cancel} 可在读条期间
 * 回滚。除只读查询外，所有方法都必须在 Bukkit 主线程调用。同一玩家、同一工位
 * 同时最多存在一个 RUNNING 会话。</p>
 */
public interface CraftService {

    RecipeBook recipes();

    /** 生成一次性报价，不检查或修改库存。 */
    CraftQuote quote(UUID playerId, String recipeId);

    /** 使用默认在线玩家背包 journal 启动；非零费用需要自定义 journal。 */
    CraftSession start(CraftQuote quote);

    /** 使用业务自定义 journal 启动，适用于仓库、经济与探针。 */
    CraftSession start(CraftQuote quote, CraftJournal journal);

    Optional<CraftSession> session(UUID sessionId);

    Optional<CraftSession> active(UUID playerId, String station);

    /**
     * 某个工位上正在读条的会话，供工位菜单显示占用、排队或拒绝重复发起。
     *
     * <p>只返回 RUNNING 会话；默认实现返回空列表，表示服务不维护工位索引。</p>
     */
    default List<CraftSession> activeAtStation(String stationId) {
        return List.of();
    }

    /** 取消读条并回滚；已完成或已失败会话不能重复取消。 */
    CraftSession cancel(UUID sessionId);

    /**
     * 取消某个工位上所有 RUNNING 会话并回滚，返回取消数量。
     *
     * <p>工位方块被破坏后由模块调用；默认实现返回 0，表示服务不支持按工位批量取消。</p>
     */
    default int cancelAtStation(String stationId) {
        return 0;
    }

    /** 读条到期的会话可手动结算；零时长配方在 start 内同步结算。 */
    CraftSession complete(UUID sessionId);

    /**
     * 重读配方目录并替换“来自配置文件”的配方。
     *
     * <p>业务通过 {@link RecipeBook#register} 注册的配方不会被清除；已在运行中的
     * 会话继续持有报价里的旧快照，结算按旧快照执行，不会因重载改变读条结果。</p>
     *
     * @return 本次加载统计与诊断；目录不存在视为 0 个配方
     */
    RecipeLoadReport reloadRecipes();
}
