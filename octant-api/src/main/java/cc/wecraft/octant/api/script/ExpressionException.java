package cc.wecraft.octant.api.script;

/**
 * 表达式求值错误。
 *
 * <p>继承 {@link RuntimeException}：编译期由 action 编译器转成诊断，运行期由
 * 阶段执行器转成阶段失败；调用方通过 {@link #code()} 做稳定分类，不要解析
 * 消息文本。</p>
 *
 * <p>稳定错误码：{@code SCRIPT_SYNTAX}、{@code SCRIPT_LENGTH_LIMIT}、
 * {@code SCRIPT_DEPTH_LIMIT}、{@code SCRIPT_STEP_LIMIT}、{@code SCRIPT_TIMEOUT}、
 * {@code SCRIPT_UNKNOWN_VARIABLE}、{@code SCRIPT_UNKNOWN_FUNCTION}、
 * {@code SCRIPT_ARITY}、{@code SCRIPT_TYPE}、{@code SCRIPT_MISSING_VARIABLE}、
 * {@code SCRIPT_DIVIDE_BY_ZERO}、{@code SCRIPT_NUMBER_RANGE}、
 * {@code SCRIPT_ARGUMENT}。</p>
 */
public final class ExpressionException extends RuntimeException {

    private final String code;
    private final int position;

    /**
     * @param code     稳定错误码
     * @param position 出错位置，1 起；未知时为 0
     * @param message  面向作者的中文说明
     */
    public ExpressionException(String code, int position, String message) {
        super(message == null ? "" : message);
        this.code = code == null || code.isBlank() ? "SCRIPT_ERROR" : code;
        this.position = Math.max(0, position);
    }

    /** 稳定错误码。 */
    public String code() {
        return code;
    }

    /** 出错字符位置（1 起）；未知时为 0。 */
    public int position() {
        return position;
    }

    /** 单行格式：{@code CODE @位置: 消息}，供日志与诊断直接展示。 */
    public String format() {
        String where = position > 0 ? " @" + position : "";
        return code + where + " " + getMessage();
    }
}
