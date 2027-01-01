package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.stat.StatKey;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 属性状态编解码基准的白盒入口。
 *
 * <p>{@link StatState} 与 {@link StatStateCodec} 是 internal 包内类型，不进入公开 API；
 * 基准模块用同包门面直接调用生产实现，避免为了基准扩大公开契约或复制一份假编码器。</p>
 */
public final class StatCodecBenchSupport {

    private static final Map<StatKey, Double> BASES;
    private static final StatState STATE;
    private static final StatStateCodec CODEC = new StatStateCodec();
    private static final String PAYLOAD;

    static {
        Map<StatKey, Double> bases = new LinkedHashMap<>();
        bases.put(StatKey.parse("octant:attack-power"), 25.0D);
        bases.put(StatKey.parse("octant:crit-chance"), 0.15D);
        bases.put(StatKey.parse("octant:crit-damage"), 1.5D);
        bases.put(StatKey.parse("octant:max-health"), 20.0D);
        bases.put(StatKey.parse("octant:defense"), 12.0D);
        bases.put(StatKey.parse("octant:speed"), 0.1D);
        bases.put(StatKey.parse("veyra:mana"), 120.0D);
        bases.put(StatKey.parse("veyra:mana-regen"), 3.5D);
        BASES = java.util.Collections.unmodifiableMap(bases);
        STATE = new StatState(BASES);
        PAYLOAD = CODEC.encode(STATE);
    }

    private StatCodecBenchSupport() {
    }

    /** 对固定 8 键快照执行一次生产级 encode + decode，返回稳定校验和。 */
    public static long roundTrip() {
        String payload = CODEC.encode(STATE);
        StatState decoded = CODEC.decode(payload);
        return payload.length() * 31L + decoded.bases().size();
    }

    /** 固定快照的键数量。 */
    public static int keys() {
        return STATE.bases().size();
    }

    /** 固定快照编码后的 UTF-16 长度，供门禁核对夹具未漂移。 */
    public static int payloadLength() {
        return PAYLOAD.length();
    }

    /** 固定快照编码后的文本，供单测做编解码语义断言。 */
    public static String payload() {
        return PAYLOAD;
    }
}
