package cc.wecraft.octant.platform.v26;

import cc.wecraft.octant.internal.library.LibraryLoaderSupport;
import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;

/**
 * 26.x 线库加载器。
 *
 * <p>行为与 1.21 线完全一致，只把 Java class major 上限换成 69（Java 25）。
 * 两条线共用同一个数据目录结构，服主从 1.21 升级到 26 时可以直接迁移
 * libraries.yml、libs 缓存与 offline-libs.zip。</p>
 */
public final class OctantPluginLoader implements PluginLoader {

    @Override
    public void classloader(PluginClasspathBuilder classpathBuilder) {
        LibraryLoaderSupport.prepare(classpathBuilder, 69);
    }
}
