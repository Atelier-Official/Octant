package cc.wecraft.octant.api;

/**
 * 配置读取/解析错误。
 *
 * <p>继承 RuntimeException，避免每个 getter 都强制 try/catch；模块启用阶段
 * 捕获后转成模块失败，命令层捕获后输出诊断。错误信息必须带文件与键路径。</p>
 */
public class ConfigException extends RuntimeException {

    private final String file;
    private final String key;

    public ConfigException(String file, String key, String message) {
        super(format(file, key, message));
        this.file = file;
        this.key = key;
    }

    public ConfigException(String file, String key, String message, Throwable cause) {
        super(format(file, key, message), cause);
        this.file = file;
        this.key = key;
    }

    public String file() {
        return file;
    }

    public String key() {
        return key;
    }

    private static String format(String file, String key, String message) {
        StringBuilder builder = new StringBuilder();
        if (file != null && !file.isBlank()) {
            builder.append(file);
        }
        if (key != null && !key.isBlank()) {
            if (builder.length() > 0) {
                builder.append(" @ ");
            }
            builder.append(key);
        }
        if (builder.length() > 0) {
            builder.append(": ");
        }
        return builder.append(message).toString();
    }
}
