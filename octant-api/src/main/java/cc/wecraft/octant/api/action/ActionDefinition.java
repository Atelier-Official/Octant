package cc.wecraft.octant.api.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 尚未编译的技能定义。
 *
 * <p>{@link #document()} 是从 YAML 归一化后的普通 Map，允许包含
 * {@code trigger}/{@code cost}/{@code target}/{@code pipeline}。编译器不会修改它。</p>
 *
 * <p>{@link #lineIndex()} 记录文档路径到 YAML 行号的映射（1 起）。
 * 从文件加载时由加载器填充；内存构造时可留空，诊断仍按 path 定位。</p>
 *
 * @param id        技能 id
 * @param namespace 命名空间
 * @param source    来源描述
 * @param document  技能文档
 * @param lineIndex 路径到行号的只读映射
 */
public record ActionDefinition(
        String id,
        String namespace,
        String source,
        Map<String, Object> document,
        Map<String, Integer> lineIndex
) {

    public ActionDefinition {
        Objects.requireNonNull(id, "id");
        namespace = namespace == null ? "" : namespace.trim();
        source = source == null ? "" : source;
        document = document == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(document));
        lineIndex = lineIndex == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(lineIndex));
    }

    /** 兼容未提供行索引的调用方。 */
    public ActionDefinition(String id, String namespace, String source, Map<String, Object> document) {
        this(id, namespace, source, document, Map.of());
    }
}
