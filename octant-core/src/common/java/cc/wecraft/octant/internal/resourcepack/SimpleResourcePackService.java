package cc.wecraft.octant.internal.resourcepack;

import cc.wecraft.octant.api.resourcepack.ResourcePack;
import cc.wecraft.octant.api.resourcepack.ResourcePackHandle;
import cc.wecraft.octant.api.resourcepack.ResourcePackService;
import cc.wecraft.octant.api.resourcepack.ResourcePackStatus;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 资源包 ZIP 写出器。
 *
 * <p>写入有两条关键约束：</p>
 * <ul>
 *   <li>先写同目录临时文件，再原子替换目标，避免玩家或 HTTP 服务读到半个 ZIP；</li>
 *   <li>条目按路径排序、时间戳固定，同样的内容得到同样的 SHA-1，便于缓存与
 *       增量分发。</li>
 * </ul>
 */
public final class SimpleResourcePackService implements ResourcePackService {

    private static final long FIXED_ENTRY_TIME = 315532800000L; // 1980-01-01

    private final JavaPlugin plugin;
    private final Path directory;

    public SimpleResourcePackService(JavaPlugin plugin, Path directory) {
        this.plugin = plugin;
        this.directory = directory.toAbsolutePath().normalize();
    }

    @Override
    public synchronized ResourcePackHandle build(ResourcePack pack) {
        if (pack == null) {
            return new ResourcePackHandle("invalid", null, "", 0, ResourcePackStatus.FAILED,
                    "resourcepack is null");
        }
        Path target = directory.resolve(pack.id() + ".zip").normalize();
        Path temp = directory.resolve(pack.id() + ".zip.tmp").normalize();
        try {
            Files.createDirectories(directory);
            Files.deleteIfExists(temp);
            MessageDigest digest = newDigest();
            try (OutputStream output = Files.newOutputStream(temp);
                 DigestOutputStream digestOutput = new DigestOutputStream(output, digest);
                 ZipOutputStream zip = new ZipOutputStream(digestOutput, StandardCharsets.UTF_8)) {
                writeEntries(zip, pack);
                zip.finish();
            }
            String sha1 = HexFormat.of().formatHex(digest.digest());
            long size = Files.size(temp);
            move(temp, target);
            plugin.getLogger().info("Resource pack built: " + target
                    + " (" + size + " bytes, sha1=" + sha1 + ")");
            return new ResourcePackHandle(pack.id(), target, sha1, size,
                    ResourcePackStatus.BUILT, "");
        } catch (IOException | RuntimeException error) {
            deleteQuietly(temp);
            plugin.getLogger().warning("Resource pack build failed: " + pack.id()
                    + " -> " + error.getMessage());
            return new ResourcePackHandle(pack.id(), null, "", 0, ResourcePackStatus.FAILED,
                    error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    @Override
    public synchronized Optional<ResourcePackHandle> find(String id) {
        if (!ResourcePack.isValidId(id)) {
            return Optional.empty();
        }
        Path path = directory.resolve(id + ".zip").normalize();
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ResourcePackHandle(id, path, sha1Of(path), Files.size(path),
                    ResourcePackStatus.BUILT, ""));
        } catch (IOException error) {
            plugin.getLogger().warning("Cannot read resource pack " + path + ": " + error.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public synchronized List<ResourcePackHandle> packs() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        try (Stream<Path> stream = Files.list(directory)) {
            stream.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".zip"))
                    .map(name -> name.substring(0, name.length() - ".zip".length()))
                    .filter(ResourcePack::isValidId)
                    .forEach(ids::add);
        } catch (IOException error) {
            plugin.getLogger().warning("Cannot list resource packs in " + directory + ": "
                    + error.getMessage());
            return List.of();
        }
        ids.sort(Comparator.naturalOrder());
        List<ResourcePackHandle> handles = new ArrayList<>(ids.size());
        for (String id : ids) {
            find(id).ifPresent(handles::add);
        }
        return List.copyOf(handles);
    }

    @Override
    public synchronized boolean delete(String id) {
        if (!ResourcePack.isValidId(id)) {
            return false;
        }
        Path path = directory.resolve(id + ".zip").normalize();
        try {
            return Files.deleteIfExists(path);
        } catch (IOException error) {
            plugin.getLogger().warning("Cannot delete resource pack " + path + ": "
                    + error.getMessage());
            return false;
        }
    }

    @Override
    public Path directory() {
        return directory;
    }

    private static void writeEntries(ZipOutputStream zip, ResourcePack pack) throws IOException {
        List<String> names = new ArrayList<>(pack.files().keySet());
        names.sort(Comparator.naturalOrder());
        zip.setLevel(Deflater.BEST_COMPRESSION);
        for (String name : names) {
            ZipEntry entry = new ZipEntry(name);
            entry.setTime(FIXED_ENTRY_TIME);
            entry.setMethod(ZipEntry.DEFLATED);
            zip.putNextEntry(entry);
            zip.write(pack.files().get(name));
            zip.closeEntry();
        }
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-1 is not available", error);
        }
    }

    private static String sha1Of(Path path) throws IOException {
        MessageDigest digest = newDigest();
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件清理失败不影响主结果。
        }
    }
}
