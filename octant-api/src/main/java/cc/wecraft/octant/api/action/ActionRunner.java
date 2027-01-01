package cc.wecraft.octant.api.action;

/**
 * 技能执行器。
 *
 * <p>约定在主线程调用；内部遇到 delay / repeat 时通过调度器续接，不会
 * 阻塞服务端线程。返回值表示“是否受理并开始执行”，延迟阶段的最终结果
 * 由执行轨迹体现。</p>
 */
public interface ActionRunner {

    /** 执行一条已编译技能。 */
    ActionResult run(ActionContext context, ActionLine line);

    /** 取消某个释放者的全部未完成执行。 */
    int cancel(ActionContext context);
}
