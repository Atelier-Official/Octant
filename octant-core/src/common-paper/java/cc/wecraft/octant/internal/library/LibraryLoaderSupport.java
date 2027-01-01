package cc.wecraft.octant.internal.library;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.library.impl.JarLibrary;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Paper PluginLoader 阶段的库准备入口。
 *
 * <p>这是 Octant 唯一能在“插件类加载之前”修改类路径的时机。两条版本线
 * 的 loader 只负责传入当前线的 class major 上限，其余解析、探测、下载、
 * 离线包、校验和报告都集中在这里，避免 1.21 与 26 出现两套行为。</p>
 *
 * <p>优先级严格按文档 16：服务端自带 → 本地缓存 → 联网下载 → 离线包。
 * 必装库失败会在写完报告后抛 IllegalStateException，让 Paper 拒绝加载
 * Octant（其余插件仍会继续启动）；可选库失败只标记 DEGRADED，不阻断
 * kernel/config。</p>
 *
 * <p>本类不读 Bukkit 配置、不建数据库连接、不初始化任何模块。它只碰
 * 文件系统、HTTP 和 Paper 的 ClassPathLibrary API。</p>
 */
public final class LibraryLoaderSupport {

    private LibraryLoaderSupport() {
    }

    /**
     * 执行一次库准备。
     *
     * @param builder        Paper 的类路径构建器
     * @param lineMaxMajor   1.21 线为 65，26 线为 69
     */
    public static void prepare(PluginClasspathBuilder builder, int lineMaxMajor) {
        new LibraryLoader(builder, lineMaxMajor).run();
    }

    private static final class LibraryLoader {

        private final PluginClasspathBuilder builder;
        private final int lineMaxMajor;
        private final Path dataDirectory;
        private final Path libsDirectory;
        private final Path cacheDirectory;
        private final ComponentLogger logger;
        private final LibraryReport report = new LibraryReport();
        private FileChannel lockChannel;
        private FileLock lock;
        private long downloadedBytes;

        private LibraryLoader(PluginClasspathBuilder builder, int lineMaxMajor) {
            this.builder = builder;
            this.lineMaxMajor = lineMaxMajor;
            this.dataDirectory = builder.getContext().getDataDirectory();
            this.libsDirectory = dataDirectory.resolve("libs");
            this.cacheDirectory = libsDirectory.resolve(".cache");
            this.logger = builder.getContext().getLogger();
        }

        private void run() {
            LibraryConfig config = null;
            try {
                Files.createDirectories(dataDirectory);
                Files.createDirectories(libsDirectory);
                Files.createDirectories(cacheDirectory);
                acquireLock();

                config = loadConfig();
                int effectiveMax = config.limits().maxClassMajor() <= 0
                        ? lineMaxMajor
                        : Math.min(config.limits().maxClassMajor(), lineMaxMajor);
                report.configure(config.mode(), lineMaxMajor, effectiveMax);
                logger.info("Octant library loader: mode=" + config.mode()
                        + ", lineMax=" + lineMaxMajor + ", effectiveMax=" + effectiveMax
                        + ", entries=" + config.entries().size());

                LibraryConfig.Limits limits = new LibraryConfig.Limits(
                        config.limits().connectTimeoutMs(),
                        config.limits().readTimeoutMs(),
                        config.limits().totalTimeoutMs(),
                        config.limits().retries(),
                        config.limits().maxSingleBytes(),
                        config.limits().maxTotalBytes(),
                        effectiveMax
                );
                LibraryDownloader downloader = new LibraryDownloader(logger, limits, cacheDirectory);

                for (LibraryConfig.Entry entry : config.entries()) {
                    resolve(entry, config, limits, downloader);
                }

                if (report.hasFatal()) {
                    logger.error("Octant library preparation failed: " + report.fatalMessage());
                } else {
                    logger.info("Octant library preparation complete: " + summary());
                }
            } catch (LibraryException error) {
                report.diagnostic(error.code(), error.getMessage());
                report.fatal(error.getMessage());
                logger.error("Octant library preparation error [" + error.code() + "]: "
                        + error.getMessage());
            } catch (Throwable error) {
                // loader 里任何未预期异常都必须变成“启动失败 + 可读原因”，
                // 否则 Paper 只会打印一段没有上下文的类加载栈。
                String message = "库加载器未预期失败: " + error.getClass().getSimpleName()
                        + ": " + error.getMessage();
                report.diagnostic("LIB001", message);
                report.fatal(message);
                logger.error("Octant library loader crashed", error);
            } finally {
                report.write(libsDirectory);
            }

            if (report.hasFatal()) {
                throw new IllegalStateException(report.fatalMessage());
            }
        }

        private void acquireLock() {
            Path lockPath = libsDirectory.resolve(".lock");
            try {
                lockChannel = FileChannel.open(lockPath,
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                lock = lockChannel.tryLock();
                if (lock == null) {
                    closeLockChannel();
                    throw new LibraryException("LIB001",
                            "另一个 Octant 实例正在写库目录: " + libsDirectory);
                }
            } catch (OverlappingFileLockException error) {
                // 同一个 JVM 里重复加载了 Octant（常见于 plugins/ 下同时放了两份构件），
                // FileLock 不允许同 JVM 重叠；把它翻译成可读诊断，而不是无上下文的崩溃。
                closeLockChannel();
                throw new LibraryException("LIB001",
                        "同一个 JVM 中已有 Octant loader 持有库目录锁: " + libsDirectory, error);
            } catch (IOException error) {
                closeLockChannel();
                throw new LibraryException("LIB001", "无法锁定库目录: " + lockPath, error);
            }
        }

        private void closeLockChannel() {
            lock = null;
            if (lockChannel == null) {
                return;
            }
            try {
                lockChannel.close();
            } catch (IOException ignored) {
                // 关闭失败不改变根因；锁会随 JVM 退出释放。
            } finally {
                lockChannel = null;
            }
        }

        private LibraryConfig loadConfig() {
            Path external = dataDirectory.resolve("libraries.yml");
            if (!Files.isRegularFile(external)) {
                try (InputStream input = LibraryLoaderSupport.class
                        .getResourceAsStream("/libraries.yml")) {
                    if (input == null) {
                        throw new LibraryException("LIB001",
                                "jar 内缺少默认 libraries.yml");
                    }
                    Files.copy(input, external);
                    logger.info("Octant created default libraries.yml: " + external);
                } catch (IOException error) {
                    throw new LibraryException("LIB001", "写入默认 libraries.yml 失败", error);
                }
            }

            String text;
            try {
                text = Files.readString(external);
            } catch (IOException error) {
                throw new LibraryException("LIB001", "读取 libraries.yml 失败: " + external, error);
            }
            Map<String, Object> root = LibraryYaml.parse(text, external.toString());
            LibraryConfig config = LibraryConfig.parse(root, external.toString());

            // 旧服务器的 libraries.yml 不会在升级时被覆盖；新增内置库必须补进内存，
            // 否则 Paper 线会缺驱动，而 Spigot 线靠 plugin.yml 仍能下载，行为不一致。
            LibraryConfig defaults = loadDefaultConfig();
            List<LibraryConfig.Entry> missing = defaults.entries().stream()
                    .filter(defaultEntry -> config.entries().stream()
                            .noneMatch(entry -> (entry.group() + ":" + entry.artifact())
                                    .equals(defaultEntry.group() + ":"
                                            + defaultEntry.artifact())))
                    .toList();
            if (!missing.isEmpty()) {
                logger.warn("Octant libraries.yml is missing bundled entries: "
                        + missing.stream().map(LibraryConfig.Entry::id)
                                .collect(java.util.stream.Collectors.joining(", "))
                        + "; using built-in defaults for this run. Update " + external);
                return config.withAdditionalEntries(missing);
            }
            return config;
        }

        private LibraryConfig loadDefaultConfig() {
            try (InputStream input = LibraryLoaderSupport.class
                    .getResourceAsStream("/libraries.yml")) {
                if (input == null) {
                    throw new LibraryException("LIB001", "jar 内缺少默认 libraries.yml");
                }
                String text = new String(input.readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                Map<String, Object> root = LibraryYaml.parse(text, "jar:libraries.yml");
                return LibraryConfig.parse(root, "jar:libraries.yml");
            } catch (IOException error) {
                throw new LibraryException("LIB001", "读取 jar 内默认 libraries.yml 失败", error);
            }
        }

        private void resolve(LibraryConfig.Entry entry, LibraryConfig config,
                            LibraryConfig.Limits limits, LibraryDownloader downloader) {
            LibraryReport.Item item = report.addItem(entry);
            try {
                // 1) 服务端已提供同类库：直接复用，不下载、不占缓存。
                if ("server-first".equals(entry.provider()) && serverProvides(entry.probeClass())) {
                    item.loaded("SERVER", "server", null, 0, "", "");
                    logger.info("Library reused from server: " + entry.coordinate());
                    return;
                }

                // 2) 本地缓存。每次命中都重新校验哈希与 class major，防止旧文件被手改。
                Path cachePath = cachePath(entry);
                if (Files.isRegularFile(cachePath)) {
                    String actual = null;
                    try {
                        actual = LibraryHashes.sha256(cachePath);
                    } catch (IOException error) {
                        logger.warn("Cannot hash cached library: " + cachePath, error);
                    }
                    if (actual != null && entry.sha256().equalsIgnoreCase(actual)
                            && validClassMajor(cachePath, limits)) {
                        item.loaded("CACHE", "cache", cachePath, size(cachePath),
                                actual, "");
                        addLibrary(item, entry, cachePath);
                        return;
                    }
                    report.diagnostic("LIB003", "缓存校验失败，已删除: " + entry.coordinate());
                    deleteQuietly(cachePath);
                }

                // 3) 联网下载；模式为 offline 时直接跳过。
                if ("online-first".equals(config.mode()) && downloadedBytes < limits.maxTotalBytes()) {
                    try {
                        LibraryDownloader.Result result = downloader.download(
                                entry, config.sources(), cachePath,
                                limits.maxTotalBytes() - downloadedBytes);
                        downloadedBytes += result.bytes();
                        item.loaded("NETWORK", result.sourceId(), result.path(),
                                result.bytes(), result.sha256(), "");
                        addLibrary(item, entry, result.path());
                        return;
                    } catch (LibraryException error) {
                        report.diagnostic(error.code(), error.getMessage());
                        logger.warn("Falling back to offline bundle for "
                                + entry.coordinate() + ": " + error.getMessage());
                    }
                }

                // 4) 离线包保底。
                try {
                    OfflineBundle.Result result = OfflineBundle.extract(
                            entry,
                            dataDirectory.resolve(config.offline().bundle()),
                            config.offline().sha256(),
                            libsDirectory,
                            cacheDirectory,
                            limits);
                    item.loaded("BUNDLE", "bundle", result.path(), result.bytes(),
                            result.sha256(), "");
                    addLibrary(item, entry, result.path());
                } catch (LibraryException error) {
                    report.diagnostic(error.code(), error.getMessage());
                    throw error;
                }
            } catch (LibraryException error) {
                report.diagnostic(error.code(), error.getMessage());
                if (entry.required()) {
                    item.failed("FAILED", error.getMessage());
                    report.fatal("必装库缺失 " + entry.coordinate() + ": " + error.getMessage());
                } else {
                    item.failed("DEGRADED", error.getMessage());
                    report.diagnostic("LIB006", "可选库不可用 " + entry.coordinate()
                            + ": " + error.getMessage());
                }
                logger.warn("Library unavailable: " + entry.coordinate() + ": " + error.getMessage());
            } catch (RuntimeException error) {
                if (entry.required()) {
                    item.failed("FAILED", error.getMessage());
                    report.fatal("必装库加载失败 " + entry.coordinate() + ": " + error.getMessage());
                } else {
                    item.failed("DEGRADED", error.getMessage());
                    report.diagnostic("LIB006", "可选库加载失败 " + entry.coordinate()
                            + ": " + error.getMessage());
                }
                logger.warn("Library failed: " + entry.coordinate(), error);
            }
        }

        private void addLibrary(LibraryReport.Item item, LibraryConfig.Entry entry, Path path) {
            try {
                builder.addLibrary(new JarLibrary(path));
                logger.info("Library joined: " + entry.coordinate() + " <= "
                        + path.getFileName());
            } catch (RuntimeException error) {
                throw new LibraryException("LIB008", "addLibrary 失败: "
                        + entry.coordinate() + " (" + path + ")", error);
            }
        }

        private boolean validClassMajor(Path path, LibraryConfig.Limits limits) {
            try {
                int major = ClassVersionScanner.maxMajor(path);
                if (major > limits.maxClassMajor()) {
                    report.diagnostic("LIB004", "缓存 class major 超限: " + path
                            + " jar=" + major + " 上限=" + limits.maxClassMajor());
                    return false;
                }
                return true;
            } catch (IOException error) {
                report.diagnostic("LIB003", "缓存 jar 无法读取: " + path);
                return false;
            }
        }

        private long size(Path path) {
            try {
                return Files.size(path);
            } catch (IOException error) {
                return 0;
            }
        }

        private Path cachePath(LibraryConfig.Entry entry) {
            Path path = libsDirectory
                    .resolve(entry.groupPath())
                    .resolve(entry.artifact())
                    .resolve(entry.version())
                    .resolve(entry.artifact() + "-" + entry.version() + ".jar")
                    .normalize();
            if (!path.startsWith(libsDirectory)) {
                throw new LibraryException("LIB001", "库缓存路径越界: " + path);
            }
            return path;
        }

        private boolean serverProvides(String className) {
            if (className == null || className.isBlank()) {
                return false;
            }
            List<ClassLoader> loaders = new ArrayList<>(3);
            loaders.add(LibraryLoaderSupport.class.getClassLoader());
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            if (context != null) {
                loaders.add(context);
            }
            loaders.add(ClassLoader.getSystemClassLoader());
            for (ClassLoader loader : loaders) {
                try {
                    Class.forName(className, false, loader);
                    return true;
                } catch (ClassNotFoundException | LinkageError ignored) {
                    // 继续尝试下一个类加载器。
                }
            }
            return false;
        }

        private String summary() {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (LibraryReport.Item item : report.items()) {
                counts.merge(item.status(), 1, Integer::sum);
            }
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                if (out.length() > 0) {
                    out.append(", ");
                }
                out.append(entry.getKey().toLowerCase(Locale.ROOT))
                        .append('=').append(entry.getValue());
            }
            return out.length() == 0 ? "0 library" : out.toString();
        }

        private static void deleteQuietly(Path path) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // 下一次启动仍会重新校验；删不掉不应阻断当前启动。
            }
        }
    }
}
