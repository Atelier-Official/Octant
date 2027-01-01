package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.stat.StatKey;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link StatState} 的文本编解码器。
 *
 * <p>格式刻意保持行式、可读、无外部 JSON 依赖：</p>
 *
 * <pre>
 * # octant stat state v1
 * base|octant:attack-power|25.0
 * </pre>
 *
 * <p>键的顺序在编码时排序，保证同一份数据得到稳定 payload；解码遇到坏行
 * 直接抛 {@link DataException}，不静默丢属性。</p>
 */
final class StatStateCodec implements Codec<StatState> {

    private static final String PREFIX = "base|";
    private static final String HEADER = "# octant stat state v1";

    @Override
    public String encode(StatState value) {
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        value.bases().entrySet().stream()
                .sorted(Map.Entry.comparingByKey((left, right) ->
                        left.key().compareTo(right.key())))
                .forEach(entry -> out.append(PREFIX)
                        .append(entry.getKey().key())
                        .append('|')
                        .append(Double.toString(entry.getValue()))
                        .append('\n'));
        return out.toString();
    }

    @Override
    public StatState decode(String payload) {
        Map<StatKey, Double> bases = new LinkedHashMap<>();
        for (String rawLine : payload.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\|", 3);
            if (parts.length != 3 || !PREFIX.equals(parts[0] + "|")) {
                throw new DataException("invalid stat state line: " + line);
            }
            try {
                StatKey key = StatKey.parse(parts[1]);
                double value = Double.parseDouble(parts[2]);
                if (!Double.isFinite(value)) {
                    throw new NumberFormatException("non-finite stat value");
                }
                bases.put(key, value);
            } catch (RuntimeException error) {
                throw new DataException("invalid stat state line: " + line, error);
            }
        }
        return new StatState(bases);
    }
}
