package cc.wecraft.octant.internal.library;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 随包离线库压缩包读取器。
 *
 * <p>离线包是断网环境的保底路径，不能假设它是可信输入：zip 条目可能
 * 带绝对路径、.. 或超大解压体积。这里先校验整包 SHA-256，再逐个检查
 * 条目路径与声明大小，只解压目标库，最后对落盘文件重新做哈希和
 * class major 校验。任何一步失败都不覆盖已有缓存。</p>
 */
final class OfflineBundle {

    private OfflineBundle() {
    }

    static Result extract(LibraryConfig.Entry entry, Path bundle, String expectedBundleSha,
                          Path libsDirectory, Path cacheDirectory,
                          LibraryConfig.Limits limits) {
        if (!Files.isRegularFile(bundle)) {
            throw new LibraryException("LIB007", "离线包不存在: " + bundle);
        }
        String sha = expectedBundleSha == null || expectedBundleSha.isBlank()
                ? sidecarSha(bundle)
                : expectedBundleSha;
        if (sha == null) {
            throw new LibraryException("LIB007", "离线包缺少 SHA-256: " + bundle);
        }
        if (!LibraryHashes.matches(bundle, sha)) {
            throw new LibraryException("LIB007", "离线包 SHA-256 不符: " + bundle);
        }

        String expectedEntry = entry.relativePath();
        try (ZipFile zip = new ZipFile(bundle.toFile())) {
            long total = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            ZipEntry matched = null;
            while (entries.hasMoreElements()) {
                ZipEntry zipEntry = entries.nextElement();
                String name = normalizeEntryName(zipEntry.getName());
                if (name == null) {
                    throw new LibraryException("LIB007", "离线包存在不安全路径: "
                            + zipEntry.getName());
                }
                if (!zipEntry.isDirectory()) {
                    long size = zipEntry.getSize();
                    if (size < 0) {
                        throw new LibraryException("LIB007", "离线包条目大小未知: " + name);
                    }
                    total += size;
                    if (size > limits.maxSingleBytes() || total > limits.maxTotalBytes()) {
                        throw new LibraryException("LIB007", "离线包解压体积超限: " + name);
                    }
                }
                if (name.equals(expectedEntry)) {
                    matched = zipEntry;
                }
            }
            if (matched == null) {
                throw new LibraryException("LIB007", "离线包缺少 " + entry.coordinate()
                        + "（期望条目 " + expectedEntry + "）");
            }

            Files.createDirectories(cacheDirectory);
            Path temp = cacheDirectory.resolve(entry.id() + "-offline-" + System.nanoTime() + ".part");
            try (InputStream input = zip.getInputStream(matched);
                 OutputStream output = Files.newOutputStream(temp)) {
                input.transferTo(output);
            }
            String actual = LibraryHashes.sha256(temp);
            if (!entry.sha256().equalsIgnoreCase(actual)) {
                throw new LibraryException("LIB003", "离线包条目 SHA-256 不符: "
                        + entry.coordinate() + " expected=" + entry.sha256() + " actual=" + actual);
            }
            int major;
            try {
                major = ClassVersionScanner.maxMajor(temp);
            } catch (IOException error) {
                throw new LibraryException("LIB003", "离线包条目无法读取: " + entry.coordinate(), error);
            }
            if (major > limits.maxClassMajor()) {
                throw new LibraryException("LIB004", "离线包 class major 超限: "
                        + entry.coordinate() + " jar=" + major + " 上限=" + limits.maxClassMajor());
            }

            Path target = libsDirectory.resolve(entry.relativePath().substring("libs/".length()))
                    .normalize();
            if (!target.startsWith(libsDirectory)) {
                throw new LibraryException("LIB007", "离线包目标路径越界: " + target);
            }
            Files.createDirectories(target.getParent());
            move(temp, target);
            return new Result(target, actual, Files.size(target), major);
        } catch (LibraryException error) {
            throw error;
        } catch (IOException error) {
            throw new LibraryException("LIB007", "离线包读取失败: " + bundle, error);
        }
    }

    private static String sidecarSha(Path bundle) {
        try {
            String value = LibraryHashes.readSidecar(bundle);
            if (value == null) {
                return null;
            }
            return value;
        } catch (IOException error) {
            return null;
        }
    }

    private static String normalizeEntryName(String raw) {
        String value = raw.replace('\\', '/');
        if (value.startsWith("/") || value.startsWith("../") || value.contains("/../")
                || value.contains("\\") || value.matches("[A-Za-z]:.*")) {
            return null;
        }
        if (value.isBlank()) {
            return null;
        }
        return value;
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException error) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(source);
        }
    }

    record Result(Path path, String sha256, long bytes, int classMajor) {
    }
}
