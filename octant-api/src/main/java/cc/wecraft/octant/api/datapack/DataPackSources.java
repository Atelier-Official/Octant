package cc.wecraft.octant.api.datapack;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 常见数据包来源的工厂。
 *
 * <p>提供内存产物、外部目录、ZIP 归档和插件 jar 内 classpath 资源目录四种来源。
 * classpath 来源不会先解压到临时目录，而是直接按 jar entry 或目录文件复制；
 * ZIP 来源允许包根直接以 {@code pack.mcmeta} 开头，也允许外面再套一层目录。</p>
 */
public final class DataPackSources {

    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");

    private DataPackSources() {
    }

    public static DataPackSource from(DataPack pack) {
        return Objects.requireNonNull(pack, "pack");
    }

    /**
     * 把插件 jar 内的资源目录包装成数据包来源。
     *
     * <p>{@code resourceRoot} 下必须直接包含 {@code pack.mcmeta}；支持 jar 内
     * 资源（包括没有目录 entry 的 zip）与 IDE 运行时未打包的 class 目录。
     * 同一个资源根被多个 classpath 重复命中时会拒绝，避免不同来源的包被静默合并。</p>
     *
     * @param id          包 ID，必须匹配 {@code [a-z0-9_.-]}，长度 1–64
     * @param loader      下游插件的 {@link ClassLoader}，不能用 Octant 自身的类加载器代替
     * @param resourceRoot jar 根相对路径，例如 {@code datapacks/myfurn}
     */
    public static DataPackSource classpath(String id, ClassLoader loader, String resourceRoot) {
        String packId = Objects.requireNonNullElse(id, "").trim();
        if (!ID_PATTERN.matcher(packId).matches()) {
            throw new IllegalArgumentException("invalid datapack id: " + id);
        }
        ClassLoader classLoader = Objects.requireNonNull(loader, "loader");
        String root = normalizeResourceRoot(resourceRoot);
        URL packMetaUrl = classLoader.getResource(root + "/pack.mcmeta");
        if (packMetaUrl == null) {
            throw new IllegalArgumentException("classpath datapack is missing " + root + "/pack.mcmeta");
        }
        return new DataPackSource() {
            @Override
            public String id() {
                return packId;
            }

            @Override
            public void writeTo(Path directory) throws IOException {
                Path targetRoot = directory.toAbsolutePath().normalize();
                Files.createDirectories(targetRoot);
                Set<String> written = new HashSet<>();
                boolean found = false;
                Enumeration<URL> roots = classLoader.getResources(root);
                while (roots.hasMoreElements()) {
                    found = true;
                    copyClasspathRoot(roots.nextElement(), root, targetRoot, written);
                }
                if (!found) {
                    copyPackMetaUrl(packMetaUrl, root, targetRoot, written);
                }
                if (!Files.isRegularFile(targetRoot.resolve("pack.mcmeta"))) {
                    throw new IOException("classpath datapack did not produce pack.mcmeta: " + root);
                }
            }
        };
    }

    private static void copyClasspathRoot(URL url, String root, Path targetRoot,
                                          Set<String> written) throws IOException {
        switch (url.getProtocol()) {
            case "jar" -> copyJar(url, root, targetRoot, written);
            case "file" -> {
                try {
                    copyFileRoot(Path.of(url.toURI()), targetRoot, written);
                } catch (URISyntaxException error) {
                    throw new IOException("invalid classpath file URL: " + url, error);
                }
            }
            default -> throw new IOException("unsupported classpath datapack URL: " + url);
        }
    }

    private static void copyPackMetaUrl(URL packMetaUrl, String root, Path targetRoot,
                                        Set<String> written) throws IOException {
        if ("jar".equals(packMetaUrl.getProtocol())) {
            copyJar(packMetaUrl, root, targetRoot, written);
            return;
        }
        if ("file".equals(packMetaUrl.getProtocol())) {
            try {
                Path meta = Path.of(packMetaUrl.toURI());
                copyFileRoot(meta.getParent(), targetRoot, written);
                return;
            } catch (URISyntaxException error) {
                throw new IOException("invalid classpath pack.mcmeta URL: " + packMetaUrl, error);
            }
        }
        throw new IOException("unsupported classpath pack.mcmeta URL: " + packMetaUrl);
    }

    private static void copyJar(URL url, String root, Path targetRoot,
                                Set<String> written) throws IOException {
        JarURLConnection connection = (JarURLConnection) url.openConnection();
        connection.setUseCaches(false);
        try (JarFile jar = connection.getJarFile()) {
            String prefix = root + "/";
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith(prefix)) {
                    continue;
                }
                String relative = name.substring(prefix.length());
                if (relative.isEmpty()) {
                    continue;
                }
                copyResource(relative, targetRoot, written, jar.getInputStream(entry));
            }
        }
    }

    private static void copyFileRoot(Path sourceRoot, Path targetRoot,
                                     Set<String> written) throws IOException {
        if (!Files.isDirectory(sourceRoot)) {
            throw new IOException("classpath datapack directory not found: " + sourceRoot);
        }
        try (Stream<Path> stream = Files.walk(sourceRoot)) {
            stream.filter(Files::isRegularFile).forEach(source -> {
                try {
                    Path relative = sourceRoot.relativize(source);
                    String path = relative.toString().replace('\\', '/');
                    copyResource(path, targetRoot, written, Files.newInputStream(source));
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
    }

    private static void copyResource(String path, Path targetRoot, Set<String> written,
                                     InputStream input) throws IOException {
        try (InputStream stream = input) {
            if (!DataPack.isAllowedPath(path)) {
                throw new IOException("unsupported datapack path: " + path);
            }
            if (!written.add(path)) {
                throw new IOException("duplicate datapack path: " + path);
            }
            Path target = targetRoot.resolve(path).normalize();
            if (!target.startsWith(targetRoot)) {
                throw new IOException("datapack path escapes target directory: " + path);
            }
            Files.createDirectories(target.getParent());
            Files.copy(stream, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String normalizeResourceRoot(String resourceRoot) {
        String root = Objects.requireNonNullElse(resourceRoot, "").trim().replace('\\', '/');
        while (root.startsWith("/")) {
            root = root.substring(1);
        }
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        if (root.isEmpty()) {
            throw new IllegalArgumentException("resourceRoot must not be blank");
        }
        for (String segment : root.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("invalid resourceRoot: " + resourceRoot);
            }
        }
        return root;
    }

    /**
     * 把 ZIP 归档包装成数据包来源。
     *
     * <p>ZIP 可以直接把 {@code pack.mcmeta} 放在根目录，也可以在外面套一层
     * 目录（例如 {@code MyPack/pack.mcmeta}）。工厂阶段会读取包根并拒绝
     * 有多个候选包根、缺少 {@code pack.mcmeta} 或含非法条目的归档。
     * 写入时按 {@link DataPack#isAllowedPath(String)} 白名单复制，跳过
     * macOS 的 {@code __MACOSX} 与 {@code .DS_Store} 元数据。</p>
     *
     * @param id      包 ID，必须匹配 {@code [a-z0-9_.-]}，长度 1–64
     * @param archive ZIP 文件路径
     */
    public static DataPackSource zip(String id, Path archive) {
        String packId = Objects.requireNonNullElse(id, "").trim();
        if (!ID_PATTERN.matcher(packId).matches()) {
            throw new IllegalArgumentException("invalid datapack id: " + id);
        }
        Path zipPath = Objects.requireNonNull(archive, "archive").toAbsolutePath().normalize();
        if (!Files.isRegularFile(zipPath)) {
            throw new IllegalArgumentException("datapack ZIP not found: " + zipPath);
        }
        String root = zipRoot(zipPath);
        return new DataPackSource() {
            @Override
            public String id() {
                return packId;
            }

            @Override
            public void writeTo(Path directory) throws IOException {
                copyZip(zipPath, root, directory);
            }
        };
    }

    private static String zipRoot(Path archive) {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            String candidateRoot = null;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = normalizeZipEntry(entry.getName());
                if (junkZipEntry(name)) {
                    continue;
                }
                String candidate;
                if (name.equals("pack.mcmeta")) {
                    candidate = "";
                } else if (name.endsWith("/pack.mcmeta")) {
                    candidate = name.substring(0, name.length() - "/pack.mcmeta".length());
                    if (candidate.indexOf('/') >= 0) {
                        continue;
                    }
                } else {
                    continue;
                }
                if (candidateRoot != null && !candidateRoot.equals(candidate)) {
                    throw new IllegalArgumentException("datapack ZIP has multiple pack roots: "
                            + candidateRoot + ", " + candidate);
                }
                candidateRoot = candidate;
            }
            if (candidateRoot == null) {
                throw new IllegalArgumentException("datapack ZIP is missing pack.mcmeta: " + archive);
            }
            return candidateRoot;
        } catch (IOException error) {
            throw new UncheckedIOException("failed to read datapack ZIP: " + archive, error);
        }
    }

    private static void copyZip(Path archive, String root, Path targetRoot) throws IOException {
        Files.createDirectories(targetRoot);
        Set<String> written = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = normalizeZipEntry(entry.getName());
                String relative;
                if (root.isEmpty()) {
                    relative = name;
                } else {
                    if (!name.startsWith(root + "/")) {
                        continue;
                    }
                    relative = name.substring(root.length() + 1);
                }
                if (relative.isEmpty() || junkZipEntry(relative)) {
                    continue;
                }
                try (InputStream input = zip.getInputStream(entry)) {
                    copyResource(relative, targetRoot, written, input);
                }
            }
        }
        if (!Files.isRegularFile(targetRoot.resolve("pack.mcmeta"))) {
            throw new IOException("datapack ZIP did not produce pack.mcmeta: " + archive);
        }
    }

    private static String normalizeZipEntry(String name) throws IOException {
        String value = Objects.requireNonNullElse(name, "").replace('\\', '/');
        if (value.isEmpty() || value.startsWith("/") || value.contains("..")) {
            throw new IOException("invalid datapack ZIP entry: " + name);
        }
        return value;
    }

    private static boolean junkZipEntry(String path) {
        return path.startsWith("__MACOSX/") || path.equals(".DS_Store")
                || path.endsWith("/.DS_Store");
    }

    /**
     * 把一个外部目录包装成数据包来源。
     *
     * <p>目录根部必须直接包含 {@code pack.mcmeta}；只复制 {@link DataPack#isAllowedPath(String)}
     * 允许的路径，包括 {@code data/}、{@code overlay_*} 根目录、旧式 {@code overlays/}
     * 以及根目录说明文件。</p>
     */
    public static DataPackSource directory(String id, Path root) {
        String packId = Objects.requireNonNullElse(id, "").trim();
        if (!ID_PATTERN.matcher(packId).matches()) {
            throw new IllegalArgumentException("invalid datapack id: " + id);
        }
        Path sourceRoot = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        if (!Files.isDirectory(sourceRoot)) {
            throw new IllegalArgumentException("datapack directory not found: " + sourceRoot);
        }
        if (!Files.isRegularFile(sourceRoot.resolve("pack.mcmeta"))) {
            throw new IllegalArgumentException("datapack directory is missing pack.mcmeta: " + sourceRoot);
        }
        return new DataPackSource() {
            @Override
            public String id() {
                return packId;
            }

            @Override
            public void writeTo(Path directory) throws IOException {
                Files.createDirectories(directory);
                try (Stream<Path> stream = Files.walk(sourceRoot)) {
                    stream.filter(Files::isRegularFile).forEach(source -> {
                        try {
                            Path relative = sourceRoot.relativize(source);
                            String path = relative.toString().replace('\\', '/');
                            if (!DataPack.isAllowedPath(path)) {
                                throw new IOException("unsupported datapack path: " + path);
                            }
                            Path target = directory.resolve(path).normalize();
                            if (!target.startsWith(directory.normalize())) {
                                throw new IOException("datapack path escapes target directory: " + path);
                            }
                            Files.createDirectories(target.getParent());
                            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                        } catch (IOException error) {
                            throw new UncheckedIOException(error);
                        }
                    });
                } catch (UncheckedIOException error) {
                    throw error.getCause();
                }
            }
        };
    }
}
