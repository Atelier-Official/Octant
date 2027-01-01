package cc.wecraft.octant.platform.v121;

import cc.wecraft.octant.internal.library.LibraryLoaderSupport;
import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;

/**
 * 1.21 线库加载器。
 *
 * <p>Paper 在真正构造 JavaPlugin 之前调用本类，这是唯一能向插件类加载器
 * 追加 jar 的阶段。具体工作交给双线共用的 {@link LibraryLoaderSupport}：
 * 读 libraries.yml、探测服务端驱动、缓存校验、联网下载、离线包回退，
 * 再把通过的 jar join 到 Paper 的插件类路径。</p>
 *
 * <p>这里只传 1.21 线的 Java class major 上限 65。loader 与主类在 Paper
 * 中分属不同类加载器，不能用静态字段传递版本线；把线信息作为参数传入
 * 是最不容易出错的方式。</p>
 */
public final class OctantPluginLoader implements PluginLoader {

    @Override
    public void classloader(PluginClasspathBuilder classpathBuilder) {
        LibraryLoaderSupport.prepare(classpathBuilder, 65);
    }
}
