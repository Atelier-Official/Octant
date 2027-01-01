package cc.wecraft.octant.api.datapack;

import java.util.Collection;
import java.util.Objects;

/**
 * 函数文件构造器。
 *
 * <p>第一版按行写入命令，不做 Brigadier 解析。复杂宏、SNBT、selector 通过
 * {@link #raw(String)} 原样写入。所有内容必须由可信代码生成；玩家输入需要
 * 调用方自行做命令转义。</p>
 */
public final class FunctionBuilder {

    private final StringBuilder body = new StringBuilder();

    public FunctionBuilder line(String command) {
        body.append(Objects.requireNonNullElse(command, "")).append('\n');
        return this;
    }

    public FunctionBuilder lines(Collection<String> commands) {
        Objects.requireNonNull(commands, "commands");
        for (String command : commands) {
            line(command);
        }
        return this;
    }

    public FunctionBuilder raw(String content) {
        body.append(Objects.requireNonNullElse(content, ""));
        return this;
    }

    public String build() {
        return body.toString();
    }
}
