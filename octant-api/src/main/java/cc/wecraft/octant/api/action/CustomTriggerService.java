package cc.wecraft.octant.api.action;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 自定义触发器：声明一个触发器名，并让下游在自己事件的时机把它打出去。
 *
 * <p>内置 16 类触发器各自绑定了 Bukkit 事件，Octant 自己注册监听器；自定义
 * 触发器不猜事件，改成“下游声明 + 下游在事件里调用 {@link #fire}”：</p>
 *
 * <pre>{@code
 * CustomTriggerService triggers = api.services()
 *         .find(CustomTriggerService.class)
 *         .orElseThrow();
 *
 * triggers.register("veyra-combo", "连携达到三层时释放");
 *
 * // 业务事件里（主线程）
 * triggers.fire(player.getUniqueId(), "veyra-combo", Map.of("combo", "3"));
 * }</pre>
 *
 * <p>技能 YAML 里照常写 {@code trigger: {type: veyra-combo}}，编译期接受任意
 * 触发器名，运行期只认已经注册过的自定义类型。</p>
 */
public interface CustomTriggerService {

    /**
     * 声明一个自定义触发器类型。
     *
     * @param type        触发器名，转小写；不能与内置 16 类或已注册类型重复
     * @param description 中文说明，供诊断与文档展示
     * @return 是否注册成功
     */
    boolean register(String type, String description);

    /**
     * 注销自定义触发器；仍被已加载技能引用时拒绝。
     */
    boolean unregister(String type);

    /** 当前已注册的自定义触发器，按字典序。 */
    List<String> customTypes();

    /** 自定义触发器的说明文本；未注册返回空串。 */
    String description(String type);

    /**
     * 以指定玩家为释放者触发一类自定义触发器。
     *
     * @param casterId 释放者 UUID，必须在线
     * @param trigger  触发器名
     * @return 实际受理的技能条数；类型未注册/未启用、玩家离线或非主线程时为 0
     */
    int fire(UUID casterId, String trigger);

    /**
     * 同上，额外带上文本占位符，供 message/title/actionbar 阶段使用。
     */
    int fire(UUID casterId, String trigger, Map<String, String> placeholders);
}
