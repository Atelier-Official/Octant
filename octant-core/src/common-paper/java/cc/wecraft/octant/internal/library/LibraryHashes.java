package cc.wecraft.octant.internal.library;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 库构建的 SHA-256 校验工具。
 *
 * <p>所有下载、缓存、离线包条目都必须经过同一条校验路径，避免出现
 * “下载时校验、缓存命中时跳过”的漏洞。哈希比较只针对十六进制字符串
 * 做大小写归一化，不把文件内容读进内存，单文件上限由调用方另行控制。</p>
 */
final class LibraryHashes {

    private static final HexFormat HEX = HexFormat.of();

    private LibraryHashes() {
    }

    static String sha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HEX.formatHex(digest.digest());
    }

    static boolean matches(Path file, String expected) {
        if (expected == null || expected.isBlank() || !Files.isRegularFile(file)) {
            return false;
        }
        try {
            return expected.trim().equalsIgnoreCase(sha256(file));
        } catch (IOException error) {
            return false;
        }
    }

    /**
     * 读取 zip 同目录的 .sha256 边车文件。
     *
     * <p>发布包可以不带旁车，但离线包存在时必须有可信哈希；优先使用
     * libraries.yml 的 offline.sha256，没有配置时读 zip.sha256 的第一段。
     * 这样既支持“配置里写死哈希”，也支持发布脚本单独生成校验文件。</p>
     */
    static String readSidecar(Path bundle) throws IOException {
        Path sidecar = bundle.resolveSibling(bundle.getFileName() + ".sha256");
        if (!Files.isRegularFile(sidecar)) {
            return null;
        }
        String value = Files.readString(sidecar).trim();
        if (value.isEmpty()) {
            return null;
        }
        String first = value.split("\\s+", 2)[0];
        return first.length() == 64 ? first : null;
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            // JDK 必须提供 SHA-256；这里不是可降级场景，直接让调用方看到根因。
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }
}
