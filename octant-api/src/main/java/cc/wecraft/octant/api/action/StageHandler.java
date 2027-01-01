package cc.wecraft.octant.api.action;

import java.util.List;
import java.util.UUID;

/**
 * 自定义阶段的执行体。
 *
 * <p>由下游插件在 {@code onEnable} 里通过 {@link StageRegistrationService#register}
 * 登记，之后技能 YAML 就能像内置阶段一样写 {@code - 阶段名: {参数}}。</p>
 *
 * <p>约定：</p>
 * <ul>
 *   <li>只在主线程调用，和内置阶段一致；需要延时请自己走 {@code OctantScheduler}，
 *       不要阻塞当前 tick；</li>
 *   <li>{@code targets} 是已解析好的目标实体 UUID；需要实体时用
 *       {@code Bukkit.getEntity(uuid)} 反查，可能为空（实体已卸载）；</li>
 *   <li>抛异常即视为该阶段失败，是否继续后续阶段由 YAML 的
 *       {@code continue-on-error} 决定，与内置阶段口径相同；</li>
 *   <li>返回后管线默认继续；需要截断管线请在处理器内记录状态并自行终止。</li>
 * </ul>
 */
@FunctionalInterface
public interface StageHandler {

    /**
     * 执行一次自定义阶段。
     *
     * @param stage   编译后的阶段，参数读 {@code stage.string/number/bool}
     * @param context 本次释放的上下文（释放者、世界、触发器、占位符）
     * @param targets 已解析的目标实体 UUID，可能为空
     * @throws Exception 抛出即标记该阶段失败
     */
    void execute(ActionStage stage, ActionContext context, List<UUID> targets) throws Exception;
}
