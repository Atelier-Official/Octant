/**
 * 库加载器的内部实现。
 *
 * <p>这里的所有类都只在 Paper 的 PluginLoader 阶段使用，不属于模块生命周期，
 * 也不通过 octant-api 暴露。下游只感知“类路径里有没有某个库”，不感知
 * 下载器、哈希校验器和离线包格式。</p>
 *
 * <p>关键边界：本包可以读 libraries.yml、使用 JDK 的 HTTP/文件 API、调用
 * Paper 的 ClassPathLibrary API；禁止读取 Bukkit 配置、初始化模块、建立
 * 数据库连接。任何业务判断都应在模块启用阶段完成。</p>
 */
package cc.wecraft.octant.internal.library;
