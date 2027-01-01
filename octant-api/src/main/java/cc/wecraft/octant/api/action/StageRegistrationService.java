package cc.wecraft.octant.api.action;

import java.util.List;

/**
 * 自定义阶段的注册入口。
 *
 * <p>内置的 20 个阶段在 action 模块启用时登记完毕；本服务只负责下游补充，
 * 不修改内置阶段的语义。注册后：</p>
 * <ul>
 *   <li>编译器立刻接受该阶段名，已加载的旧技能不会被自动重编译；</li>
 *   <li>{@link StageRegistry#supports(String)} 与 {@link StageRegistry#descriptors()}
 *       能看到它，诊断命令与编辑器按同一份表展示；</li>
 *   <li>注销后新技能不再接受该阶段名，但已经有技能引用它时注销会被拒绝，
 *       避免出现“编译通过、运行期找不到处理器”的半套状态。</li>
 * </ul>
 *
 * <p>线程约定：注册与注销都应在主线程、模块启用阶段完成，不要在技能执行
 * 过程中动态改表。</p>
 */
public interface StageRegistrationService {

    /**
     * 注册一个自定义阶段。
     *
     * @param descriptor 阶段元数据，类型名不能与内置阶段或已注册阶段重复
     * @param handler    执行体
     * @return 是否注册成功；类型重复、参数为空时返回 {@code false}
     */
    boolean register(StageDescriptor descriptor, StageHandler handler);

    /**
     * 注销一个自定义阶段。
     *
     * @return 是否注销成功；类型不存在或仍被已加载技能引用时返回 {@code false}
     */
    boolean unregister(String type);

    /** 当前已注册的自定义阶段类型，按字典序。 */
    List<String> customTypes();
}
