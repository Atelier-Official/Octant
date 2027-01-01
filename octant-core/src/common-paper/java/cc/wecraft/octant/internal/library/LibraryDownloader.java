package cc.wecraft.octant.internal.library;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

/**
 * 白名单 Maven 仓库下载器。
 *
 * <p>下载路径只由固定坐标拼出，不接受配置里的单构件直链，也不跟随
 * HTTP 重定向：仓库根 + group/artifact/version 是唯一可审计的来源。
 * 每个文件先写 .part，边读边计数并计算 SHA-256，校验通过后才原子
 * 改名；失败、超限、哈希不符都删除临时文件，绝不把半截文件留给下一次
 * 缓存命中。</p>
 *
 * <p>网络只是加速路径。调用方在下载失败后仍会尝试离线包；因此这里的
 * 异常带具体来源和状态码，方便 report 与启动日志直接指出“哪个源失败”。</p>
 */
final class LibraryDownloader {

    private static final HexFormat HEX = HexFormat.of();

    private final ComponentLogger logger;
    private final LibraryConfig.Limits limits;
    private final Path cacheDirectory;

    LibraryDownloader(ComponentLogger logger, LibraryConfig.Limits limits, Path cacheDirectory) {
        this.logger = logger;
        this.limits = limits;
        this.cacheDirectory = cacheDirectory;
    }

    /**
     * 尝试从所有启用源下载。
     *
     * @param remainingTotal 本次启动剩余可下载总量，避免多库叠加超过上限
     * @return 成功下载并已校验的最终文件信息
     */
    Result download(LibraryConfig.Entry entry, List<LibraryConfig.Source> sources,
                     Path target, long remainingTotal) {
        Throwable last = null;
        for (LibraryConfig.Source source : sources) {
            if (!source.enabled()) {
                continue;
            }
            for (int attempt = 1; attempt <= limits.retries() + 1; attempt++) {
                try {
                    Result result = downloadOnce(entry, source, target, remainingTotal);
                    return result;
                } catch (LibraryException error) {
                    last = error;
                    logger.warn("Library download failed: " + entry.coordinate()
                            + " from " + source.id() + " attempt " + attempt
                            + ": " + error.getMessage());
                } catch (RuntimeException error) {
                    last = error;
                    logger.warn("Library download error: " + entry.coordinate()
                            + " from " + source.id() + " attempt " + attempt, error);
                }
            }
        }
        if (last instanceof LibraryException libraryError) {
            throw libraryError;
        }
        throw new LibraryException("LIB002", "无法下载 " + entry.coordinate()
                + "，已尝试 " + sources.size() + " 个源", last);
    }

    private Result downloadOnce(LibraryConfig.Entry entry, LibraryConfig.Source source,
                                Path target, long remainingTotal) {
        String artifactPath = entry.groupPath() + "/" + entry.artifact() + "/"
                + entry.version() + "/" + entry.artifact() + "-" + entry.version() + ".jar";
        URI uri;
        try {
            uri = new URI(source.url() + "/" + artifactPath);
        } catch (Exception error) {
            throw new LibraryException("LIB001", "下载 URL 拼接失败: " + source.url(), error);
        }

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(limits.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(limits.readTimeoutMs()))
                .header("User-Agent", "Octant-LibraryLoader/1.0")
                .GET()
                .build();

        Path part = cacheDirectory.resolve(entry.id() + "-" + System.nanoTime() + ".part");
        long allowed = Math.min(limits.maxSingleBytes(), remainingTotal);
        try {
            Files.createDirectories(cacheDirectory);
            CompletableFuture<HttpResponse<InputStream>> future =
                    client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> response;
            try {
                response = future.get(limits.totalTimeoutMs(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException error) {
                future.cancel(true);
                throw new LibraryException("LIB002", "下载超时: " + uri, error);
            } catch (InterruptedException error) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new LibraryException("LIB002", "下载被中断: " + uri, error);
            } catch (ExecutionException error) {
                throw new LibraryException("LIB002", "下载请求失败: " + uri, error.getCause());
            }

            try (InputStream input = response.body()) {
                if (response.statusCode() != 200) {
                    throw new LibraryException("LIB002", "HTTP " + response.statusCode()
                            + ": " + uri);
                }
                long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                if (declared > allowed) {
                    throw new LibraryException("LIB002", "文件超过大小上限: " + declared
                            + " > " + allowed);
                }

                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long count = 0;
                byte[] buffer = new byte[8192];
                try (var output = Files.newOutputStream(part)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        count += read;
                        if (count > allowed) {
                            throw new LibraryException("LIB002", "下载超过大小上限: " + allowed);
                        }
                        digest.update(buffer, 0, read);
                        output.write(buffer, 0, read);
                    }
                }

                String actual = HEX.formatHex(digest.digest());
                if (!entry.sha256().equalsIgnoreCase(actual)) {
                    throw new LibraryException("LIB003", "SHA-256 不符: " + entry.coordinate()
                            + " expected=" + entry.sha256() + " actual=" + actual);
                }
                int major;
                try {
                    major = ClassVersionScanner.maxMajor(part);
                } catch (IOException error) {
                    throw new LibraryException("LIB003", "下载的 jar 无法读取: " + uri, error);
                }
                if (major > limits.maxClassMajor()) {
                    throw new LibraryException("LIB004", "class major 超限: " + entry.coordinate()
                            + " jar=" + major + " 当前上限=" + limits.maxClassMajor());
                }

                Files.createDirectories(target.getParent());
                moveAtomically(part, target);
                return new Result(target, actual, count, source.id(), major);
            }
        } catch (LibraryException error) {
            deleteQuietly(part);
            throw error;
        } catch (IOException error) {
            deleteQuietly(part);
            throw new LibraryException("LIB002", "下载或写入失败: " + uri, error);
        } catch (java.security.NoSuchAlgorithmException error) {
            deleteQuietly(part);
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException error) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件删不掉时留给下一次启动的缓存校验处理。
        }
    }

    record Result(Path path, String sha256, long bytes, String sourceId, int classMajor) {
    }
}
