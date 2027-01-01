package cc.wecraft.octant.api;

import java.util.Objects;

/**
 * 下游访问 Octant 的唯一静态入口。
 *
 * <p>为什么需要静态入口：Bukkit/Paper 的下游插件没有依赖注入容器，不能让
 * 每个插件自己 new 一份内核。这里用一个 volatile 字段做极轻量的服务定位，
 * 内核启动时 install，关闭时 uninstall。</p>
 *
 * <p>只在内核启动、且就绪门打开后才应调用 {@link #api()}；启动期拿到异常
 * 是预期行为，调用方应改用能力探测或延迟到 READY 之后。</p>
 */
public final class Octant {

    /**
     * volatile 保证跨线程可见性；install/uninstall 都发生在主线程，
     * 但下游可能在其他线程读取。
     */
    private static volatile OctantApi api;

    private Octant() {
        // 纯静态入口，禁止实例化。
    }

    /**
     * 获取内核 API。未安装时抛异常，避免下游拿到 null 后继续用空引用。
     */
    public static OctantApi api() {
        OctantApi current = api;
        if (current == null) {
            throw new IllegalStateException("Octant is not ready yet");
        }
        return current;
    }

    /**
     * 只做布尔判断，不抛异常；适合下游在 onLoad 阶段探测内核是否存在。
     */
    public static boolean isInstalled() {
        return api != null;
    }

    /**
     * 仅供内核在启动期调用；下游不得调用。
     *
     * <p>设为 public 是因为 API 与内核分属不同包，包级私有无法跨包调用；
     * 用 Javadoc 约束调用方，而不是把安装入口藏到反射里。</p>
     */
    public static void install(OctantApi value) {
        api = Objects.requireNonNull(value, "value");
    }

    /**
     * 仅供内核在禁用期调用；下游不得调用。
     */
    public static void uninstall() {
        api = null;
    }
}
