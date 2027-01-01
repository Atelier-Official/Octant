package cc.wecraft.octant.internal;

/**
 * 当前构件所在的 Paper 版本线。
 *
 * <p>为什么不用 loader 写静态标记：Paper 的 {@code PluginLoader} 与
 * {@code JavaPlugin} 主类分属不同的类加载器，loader 里设置的静态字段
 * 在核心类里不可见（实测 26 构件会被误判为 1.21）。因此改为探测本构件
 * 内是否包含某个平台 loader 的 class 资源。</p>
 *
 * <p>每个核心构件只包含自己的平台 loader：1.21 构件有
 * {@code platform/v121/OctantPluginLoader.class}，26 构件有
 * {@code platform/v26/OctantPluginLoader.class}。资源查找由当前插件类加载器
 * 执行，能准确反映“我来自哪个 jar”。</p>
 */
public final class OctantPlatform {

    /** 资源路径，避免在代码里拼包名时写错。 */
    private static final String V26_LOADER_RESOURCE =
            "cc/wecraft/octant/platform/v26/OctantPluginLoader.class";

    /** 显式覆盖值；测试或诊断工具可以调用 {@link #setLine(String)}。 */
    private static volatile String override;

    /** 探测结果缓存；类加载器在插件生命周期内不变，探测一次即可。 */
    private static volatile String detected;

    private OctantPlatform() {
    }

    public static String line() {
        String value = override;
        if (value != null) {
            return value;
        }
        String cache = detected;
        if (cache != null) {
            return cache;
        }
        synchronized (OctantPlatform.class) {
            if (detected == null) {
                detected = detect();
            }
            return detected;
        }
    }

    /**
     * 只用资源存在性判断版本线；找不到 26 loader 时按 1.21 处理。
     */
    private static String detect() {
        ClassLoader loader = OctantPlatform.class.getClassLoader();
        if (loader != null && loader.getResource(V26_LOADER_RESOURCE) != null) {
            return "v26";
        }
        return "v121";
    }

    /**
     * 仅测试/诊断使用。正常运行时不要调用，避免覆盖资源探测结果。
     */
    public static void setLine(String value) {
        if (!"v121".equals(value) && !"v26".equals(value)) {
            throw new IllegalArgumentException("unknown platform line: " + value);
        }
        override = value;
    }
}
