package cc.wecraft.octant.internal.library;

/**
 * 库加载阶段的可诊断异常。
 *
 * <p>loader 运行在 Paper 的插件类加载阶段，此时没有 config 模块、没有
 * Bukkit 服务，也没有机会把错误交给模块状态表。因此这里把诊断码和
 * 人话消息放在同一个异常里，最终既写入 report.json，也直接抛给 Paper
 * 启动日志，避免出现“插件没起来但不知道为什么”的黑盒。</p>
 */
public final class LibraryException extends RuntimeException {

    private final String code;

    public LibraryException(String code, String message) {
        super(message);
        this.code = code;
    }

    public LibraryException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    /** LIB001–LIB008，与文档 16 的诊断表对应。 */
    public String code() {
        return code;
    }
}
