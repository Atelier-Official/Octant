package cc.wecraft.octant.api.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 编译后的单个阶段。
 *
 * <p>参数保留为只读 Map，便于下游扩展阶段读取；键名使用技能 YAML 中的
 * 原样写法，例如 {@code amount}、{@code particle}。嵌套阶段放在
 * {@link #children()}，目前由 repeat / probability / condition 的 then 分支使用；
 * {@link #elseChildren()} 保存 condition 的 else 分支（没有时为空列表）。</p>
 *
 * @param type            阶段类型，例如 {@code damage}
 * @param parameters      阶段参数
 * @param children        嵌套管线，没有时为空列表
 * @param elseChildren    条件分支的 else 管线，没有时为空列表
 * @param continueOnError 该阶段失败后是否继续后续阶段
 */
public record ActionStage(
        String type,
        Map<String, Object> parameters,
        List<ActionStage> children,
        List<ActionStage> elseChildren,
        boolean continueOnError
) {

    public ActionStage {
        type = type == null ? "" : type.trim().toLowerCase();
        parameters = parameters == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
        children = List.copyOf(children == null ? List.of() : children);
        elseChildren = List.copyOf(elseChildren == null ? List.of() : elseChildren);
    }

    /**
     * 兼容旧调用方的四参构造：没有 else 分支。
     *
     * @param type            阶段类型
     * @param parameters      阶段参数
     * @param children        嵌套管线
     * @param continueOnError 失败后是否继续
     */
    public ActionStage(
            String type,
            Map<String, Object> parameters,
            List<ActionStage> children,
            boolean continueOnError) {
        this(type, parameters, children, List.of(), continueOnError);
    }

    /** 读取字符串参数，缺失时返回默认值。 */
    public String string(String key, String fallback) {
        Object value = parameters.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    /** 读取 double 参数，缺失或非法时返回默认值。 */
    public double number(String key, double fallback) {
        Object value = parameters.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    /** 读取 int 参数。 */
    public int integer(String key, int fallback) {
        return (int) Math.round(number(key, fallback));
    }

    /** 读取 boolean 参数。 */
    public boolean bool(String key, boolean fallback) {
        Object value = parameters.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text);
        }
        return fallback;
    }
}
