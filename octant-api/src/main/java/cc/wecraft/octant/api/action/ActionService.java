package cc.wecraft.octant.api.action;

import java.util.List;
import java.util.Optional;

/**
 * action 模块聚合服务：编译、执行、技能表与子注册表。
 *
 * <p>下游通常只依赖 {@link #compiler()} 与 {@link #runner()}；需要按 id
 * 释放技能或热重载时再用 {@link #find(String)} / {@link #reload()}。</p>
 */
public interface ActionService {

    ActionCompiler compiler();

    ActionRunner runner();

    StageRegistry stages();

    TriggerRegistry triggers();

    /** 注册已编译技能；同 id 覆盖旧定义。 */
    void register(ActionLine line);

    /** 按完整 id 查找技能。 */
    Optional<ActionLine> find(String id);

    /** 当前全部技能。 */
    List<ActionLine> all();

    /** 重新读取技能目录并替换技能表。 */
    void reload();
}
