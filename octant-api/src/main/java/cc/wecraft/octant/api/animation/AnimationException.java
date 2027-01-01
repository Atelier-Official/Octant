package cc.wecraft.octant.api.animation;

/**
 * 动画与粒子预设错误。
 *
 * <p>继承 {@link RuntimeException}，调用方通过 {@link #code()} 做稳定分类，
 * 不要解析消息文本。稳定错误码：</p>
 * <ul>
 *   <li>{@code ANIMATION_UNKNOWN}：时间线 ID 未注册；</li>
 *   <li>{@code ANIMATION_LIMIT}：超过轨道/关键帧/时长/活跃播放上限；</li>
 *   <li>{@code ANIMATION_CONFLICT}：同作用域存在更高优先级播放，或同优先级在
 *       {@code ignore} 策略下被拒绝；</li>
 *   <li>{@code ANIMATION_TICK}：求值时传入负 tick；</li>
 *   <li>{@code PRESET_UNKNOWN}：粒子预设 ID 未找到；</li>
 *   <li>{@code PRESET_PARAMETER_UNKNOWN}：预设参数 schema 中不存在该参数；</li>
 *   <li>{@code PRESET_PARAMETER_INVALID}：参数类型/范围/枚举值非法；</li>
 *   <li>{@code PRESET_LIMIT}：解析后的粒子数超过模块 {@code max-particles}。</li>
 * </ul>
 */
public final class AnimationException extends RuntimeException {

    private final String code;

    public AnimationException(String code, String message) {
        super(message == null ? "" : message);
        this.code = code == null || code.isBlank() ? "ANIMATION_ERROR" : code;
    }

    /** 稳定错误码。 */
    public String code() {
        return code;
    }

    /** 单行格式：{@code CODE: 消息}。 */
    public String format() {
        return code + ": " + getMessage();
    }
}
