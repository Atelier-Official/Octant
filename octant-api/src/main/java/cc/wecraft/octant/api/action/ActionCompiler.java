package cc.wecraft.octant.api.action;

import java.util.List;

/**
 * 技能编译器。
 *
 * <p>实现必须无副作用地校验文档；同一份输入应得到确定结果。编译失败
 * 抛 {@link ActionException}，一次携带全部诊断，方便 CLI 一次性列出。</p>
 */
public interface ActionCompiler {

    /** 编译技能；失败时抛出带完整诊断的异常。 */
    ActionLine compile(ActionDefinition definition) throws ActionException;

    /** 只诊断，不抛异常。 */
    List<ActionDiagnostic> diagnose(ActionDefinition definition);

    /** 让某个 id 的编译缓存失效；没有缓存时为空操作。 */
    void invalidate(String id);
}
