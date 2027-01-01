package cc.wecraft.octant.api.work;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 一次读条请求：谁、哪个业务、按什么键串行、读多久。
 *
 * <p>只描述时序，不描述结果。成功、失败、产出什么由业务在
 * {@code WorkSessionFinishedEvent} 之后自行决定；框架不掷概率、不算经验。</p>
 *
 * @param holder        持有者；框架不校验在线，由业务保证读条期间可见
 * @param businessKey   业务幂等键，写进日志与事件，便于排查
 * @param serialKey     串行键；同一键同时只允许一个会话，空串表示不串行
 * @param durationTicks 读条时长（tick），必须为正
 * @param payload       业务附加的只读字符串，框架不解释
 */
public record WorkSpec(UUID holder, String businessKey, String serialKey,
                       int durationTicks, Map<String, String> payload) {

    public WorkSpec {
        Objects.requireNonNull(holder, "holder");
        businessKey = requireText(businessKey, "businessKey");
        serialKey = serialKey == null ? "" : serialKey.trim();
        if (durationTicks < 1) {
            throw new IllegalArgumentException("durationTicks must be positive");
        }
        payload = payload == null ? Map.of() : Map.copyOf(payload);
    }

    /** 不串行、无载荷的常用形态。 */
    public static WorkSpec of(UUID holder, String businessKey, int durationTicks) {
        return new WorkSpec(holder, businessKey, "", durationTicks, Map.of());
    }

    public WorkSpec withSerialKey(String key) {
        return new WorkSpec(holder, businessKey, key, durationTicks, payload);
    }

    public WorkSpec withPayload(Map<String, String> values) {
        return new WorkSpec(holder, businessKey, serialKey, durationTicks, values);
    }

    /** 是否参与串行键互斥。 */
    public boolean serialized() {
        return !serialKey.isEmpty();
    }

    private static String requireText(String value, String name) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return text;
    }
}
