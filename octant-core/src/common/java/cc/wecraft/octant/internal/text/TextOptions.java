package cc.wecraft.octant.internal.text;

/**
 * text 模块的运行参数，来自 modules/text.yml。
 *
 * <p>使用不可变 record，避免运行期被其它模块或命令改坏；重载配置时由模块
 * 重新构造服务，而不是修改旧实例。</p>
 */
public record TextOptions(int maxLength, int maxDepth, int cacheSize, boolean strict, boolean legacyCodes) {

    static TextOptions defaults() {
        return new TextOptions(4096, 32, 4096, true, false);
    }

    public TextOptions {
        if (maxLength < 256) {
            maxLength = 256;
        }
        if (maxDepth < 4) {
            maxDepth = 4;
        }
        if (cacheSize < 0) {
            cacheSize = 0;
        }
    }
}
