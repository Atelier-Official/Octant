package cc.wecraft.octant.api.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 一次动作释放的上下文。
 *
 * <p>刻意只使用 {@link UUID} 而不是 Player/Entity，保证 1.21 与 26.x 共用
 * 同一份 API。模块实现再按 UUID 解析真实实体。</p>
 *
 * @param casterId     释放者 UUID
 * @param targetId     可选的主目标 UUID；为空时交给 {@link ActionTarget} 解析
 * @param worldName    释放时所在世界名，可用于延迟阶段跨世界校验
 * @param trigger      触发来源，例如 {@code right-click}、{@code command}
 * @param placeholders 文本占位符，供消息、标题、ActionBar 使用
 * @param variables    业务变量，例如 {@code energy}、{@code combo}
 */
public record ActionContext(
        UUID casterId,
        UUID targetId,
        String worldName,
        String trigger,
        Map<String, String> placeholders,
        Map<String, Object> variables
) {

    public ActionContext {
        Objects.requireNonNull(casterId, "casterId");
        worldName = worldName == null ? "" : worldName;
        trigger = trigger == null ? "api" : trigger;
        placeholders = placeholders == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(placeholders));
        variables = variables == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(variables));
    }

    /** 最小上下文：只带释放者。 */
    public static ActionContext of(UUID casterId) {
        return new ActionContext(casterId, null, "", "api", Map.of(), Map.of());
    }
}
