package cc.wecraft.octant.api.animation;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 动画时间线服务（{@link cc.wecraft.octant.api.Capability#ANIMATION}）。
 *
 * <p>只做服务端时间线：注册不可变定义、纯函数求值、通过 Octant 调度器逐 tick
 * 推进播放句柄并按作用域做优先级/冲突控制。服务不直接生成粒子或操作实体，
 * 由监听器、下游插件或 action 的 {@code particle} 阶段消费；不承诺客户端
 * 平滑插值。</p>
 *
 * <p>所有会改动注册表/播放表的方法应在主线程调用；监听器回调由调度器
 * 在主线程触发（首次第 0 帧在 {@code play} 调用线程同步触发）。</p>
 */
public interface AnimationService {

    /**
     * 注册时间线；同 ID 覆盖旧定义（已启动的旧播放句柄继续持有旧定义对象）。
     *
     * @throws AnimationException {@code ANIMATION_LIMIT} 超过模块限额
     */
    void register(AnimationDefinition definition);

    /**
     * 注销时间线，并停止所有引用该定义的活跃播放。
     *
     * @return 原来是否存在该定义
     */
    boolean unregister(String id);

    /** 按 ID 查找已注册定义。 */
    Optional<AnimationDefinition> find(String id);

    /** 全部已注册定义 ID（字典序、不可变）。 */
    Set<String> ids();

    /**
     * 在给定 tick 上对定义求值（不要求已注册）。
     *
     * @throws AnimationException {@code ANIMATION_TICK} tick 为负
     */
    AnimationSample evaluate(AnimationDefinition definition, long tick);

    /**
     * 对已注册定义求值。
     *
     * @throws AnimationException {@code ANIMATION_UNKNOWN} 未注册；
     *                            {@code ANIMATION_TICK} tick 为负
     */
    AnimationSample evaluate(String definitionId, long tick);

    /** 使用定义默认优先级播放（无监听器）。 */
    AnimationHandle play(String definitionId, String scopeKey);

    /**
     * 在指定作用域播放时间线。
     *
     * <p>冲突规则：同 {@code scopeKey} 已有活跃播放时，较低优先级的新播放被
     * 拒绝（{@code ANIMATION_CONFLICT}）；较高优先级抢占旧播放；优先级相同
     * 由模块冲突策略决定（{@code replace} 抢占，{@code ignore} 拒绝）。
     * 全局活跃数达到 {@link AnimationLimits#maxActivePlaybacks()} 时抛
     * {@code ANIMATION_LIMIT}。{@code scopeKey} 为空白时归一化为
     * {@code global}。</p>
     *
     * @param listener 可为 {@code null}（仅维护句柄生命周期）
     */
    AnimationHandle play(String definitionId, String scopeKey, int priority, AnimationListener listener);

    /** 当前活跃播放句柄快照。 */
    List<AnimationHandle> active();

    /** 停止全部活跃播放并返回停止数量。 */
    int stopAll();

    /** 当前模块限额。 */
    AnimationLimits limits();
}
