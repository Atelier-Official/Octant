package cc.wecraft.octant.internal.library;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 读取 jar 内 class 文件的最大 major 版本。
 *
 * <p>Paper 1.21 线运行在 Java 21（major 65），26 线运行在 Java 25
 * （major 69）。只靠“能打开 zip”不能判断库是否能在当前 JVM 加载；
 * 一个用 Java 25 编译的 sqlite 驱动放进 1.21 线，会在第一次
 * Class.forName 时抛 UnsupportedClassVersionError，晚失败比早失败难查。</p>
 *
 * <p>多版本 jar 的 META-INF/versions 目录也会扫描：即使当前 JVM 不会
 * 选中更高版本，放在离线包里仍然是不稳定因素，P1 直接按最严格版本拒绝。</p>
 */
final class ClassVersionScanner {

    private static final int CLASS_MAGIC = 0xCAFEBABE;

    private ClassVersionScanner() {
    }

    /** 返回 jar 内最大 class major；没有 class 文件返回 0。 */
    static int maxMajor(Path jar) throws IOException {
        int max = 0;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".class")) {
                    continue;
                }
                try (InputStream raw = zip.getInputStream(entry);
                     DataInputStream input = new DataInputStream(raw)) {
                    byte[] header = input.readNBytes(8);
                    if (header.length < 8) {
                        continue;
                    }
                    ByteBuffer buffer = ByteBuffer.wrap(header);
                    if (buffer.getInt(0) != CLASS_MAGIC) {
                        continue;
                    }
                    int major = buffer.getShort(6) & 0xFFFF;
                    if (major > max) {
                        max = major;
                    }
                }
            }
        }
        return max;
    }
}
