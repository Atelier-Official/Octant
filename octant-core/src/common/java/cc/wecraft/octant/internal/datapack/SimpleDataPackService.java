package cc.wecraft.octant.internal.datapack;

import cc.wecraft.octant.api.datapack.DataPack;
import cc.wecraft.octant.api.datapack.DataPackApplyResult;
import cc.wecraft.octant.api.datapack.DataPackHandle;
import cc.wecraft.octant.api.datapack.DataPackService;
import cc.wecraft.octant.api.datapack.DataPackSource;
import cc.wecraft.octant.api.datapack.DataPackStatus;
import cc.wecraft.octant.api.datapack.DataPackValidator;
import cc.wecraft.octant.api.datapack.ValidationReport;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 数据包服务的默认实现。
 *
 * <p>默认只做“暂存目录 -> 世界 datapacks -> 重启生效”，不调用
 * {@code DatapackManager#refreshPacks()} 或 {@code Server#reloadData()}。
 * 配置 {@code apply-mode: reload} 时，{@link #apply(DataPackHandle)} 才尝试
 * 运行期刷新；它仍是全局 reload，失败会退回 {@link DataPackStatus#RESTART_REQUIRED}，
 * 不会静默报告成功。</p>
 */
public final class SimpleDataPackService implements DataPackService {

    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");

    private final Plugin plugin;
    private final Path stagingRoot;
    private final Path worldDatapacks;
    private final boolean installToWorld;
    private final int maxFiles;
    private final long maxBytes;
    private final DataPackValidator validator;
    private final boolean runtimeReload;

    public SimpleDataPackService(Plugin plugin, Path stagingRoot, Path worldDatapacks,
                                 boolean installToWorld, int maxFiles, long maxBytes) {
        this(plugin, stagingRoot, worldDatapacks, installToWorld, maxFiles, maxBytes,
                new SimpleDataPackValidator(maxFiles, maxBytes), false);
    }

    public SimpleDataPackService(Plugin plugin, Path stagingRoot, Path worldDatapacks,
                                 boolean installToWorld, int maxFiles, long maxBytes,
                                 DataPackValidator validator) {
        this(plugin, stagingRoot, worldDatapacks, installToWorld, maxFiles, maxBytes,
                validator, false);
    }

    public SimpleDataPackService(Plugin plugin, Path stagingRoot, Path worldDatapacks,
                                 boolean installToWorld, int maxFiles, long maxBytes,
                                 boolean runtimeReload) {
        this(plugin, stagingRoot, worldDatapacks, installToWorld, maxFiles, maxBytes,
                new SimpleDataPackValidator(maxFiles, maxBytes), runtimeReload);
    }

    public SimpleDataPackService(Plugin plugin, Path stagingRoot, Path worldDatapacks,
                                 boolean installToWorld, int maxFiles, long maxBytes,
                                 DataPackValidator validator, boolean runtimeReload) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.stagingRoot = Objects.requireNonNull(stagingRoot, "stagingRoot").toAbsolutePath().normalize();
        this.worldDatapacks = Objects.requireNonNull(worldDatapacks, "worldDatapacks").toAbsolutePath().normalize();
        this.installToWorld = installToWorld;
        this.maxFiles = Math.max(1, maxFiles);
        this.maxBytes = Math.max(1L, maxBytes);
        this.validator = Objects.requireNonNull(validator, "validator");
        this.runtimeReload = runtimeReload;
    }

    @Override
    public DataPackValidator validator() {
        return validator;
    }

    @Override
    public DataPackHandle install(DataPack pack) {
        Objects.requireNonNull(pack, "pack");
        ValidationReport report = validator.validate(pack);
        if (!report.valid()) {
            return failedHandle(pack.id(), stagingRoot.resolve(pack.id()), report.summary());
        }
        return installSource(pack.id(), pack, pack.files().size(), textBytes(pack.files().values()));
    }

    @Override
    public DataPackHandle install(DataPackSource source) {
        Objects.requireNonNull(source, "source");
        return installSource(source.id(), source, -1, -1);
    }

    @Override
    public Optional<DataPackHandle> find(String id) {
        if (!validId(id)) {
            return Optional.empty();
        }
        Path staged = stagingRoot.resolve(id);
        if (!Files.isDirectory(staged)) {
            return Optional.empty();
        }
        return Optional.of(handle(id, staged, statusFor(id), ""));
    }

    @Override
    public List<DataPackHandle> packs() {
        if (!Files.isDirectory(stagingRoot)) {
            return List.of();
        }
        List<DataPackHandle> handles = new ArrayList<>();
        try (Stream<Path> stream = Files.list(stagingRoot)) {
            stream.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(id -> !id.startsWith(".tmp-"))
                    .filter(SimpleDataPackService::validId)
                    .sorted()
                    .forEach(id -> handles.add(handle(id, stagingRoot.resolve(id), statusFor(id), "")));
        } catch (IOException error) {
            plugin.getLogger().warning("Failed to list Octant datapacks: " + error.getMessage());
        }
        return List.copyOf(handles);
    }

    @Override
    public DataPackApplyResult apply(DataPackHandle handle) {
        if (handle == null) {
            return new DataPackApplyResult(DataPackStatus.FAILED, "handle is null");
        }
        Path staged = handle.stagedPath();
        if (staged == null || !Files.isDirectory(staged)) {
            return new DataPackApplyResult(DataPackStatus.FAILED, "staged datapack not found: " + handle.id());
        }
        if (!installToWorld) {
            return new DataPackApplyResult(DataPackStatus.STAGED,
                    "install-to-world is disabled; datapack remains staged");
        }
        if (runtimeReload && !plugin.getServer().isPrimaryThread()) {
            return new DataPackApplyResult(DataPackStatus.FAILED,
                    "apply-mode=reload requires the server thread; call apply() from a sync task");
        }
        Path target = worldDatapacks.resolve(handle.id());
        try {
            copyDirectory(staged, target);
            if (handle instanceof SimpleDataPackHandle simple) {
                simple.installedPath(target);
                if (runtimeReload) {
                    return applyAtRuntime(simple, target);
                }
                simple.status(DataPackStatus.RESTART_REQUIRED,
                        "copied to " + target + "; restart the server to load this datapack");
            }
            return new DataPackApplyResult(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; restart the server to load this datapack");
        } catch (IOException | RuntimeException error) {
            if (handle instanceof SimpleDataPackHandle simple) {
                simple.status(DataPackStatus.FAILED, error.getMessage());
            }
            return new DataPackApplyResult(DataPackStatus.FAILED,
                    "failed to install datapack " + handle.id() + ": " + error.getMessage());
        }
    }

    /**
     * 运行期刷新：Paper 先重新扫描世界 datapacks，再启用目标包，最后执行全局
     * {@code reloadData()}。任何一步失败都保留“已复制、需重启”的真实状态，
     * 避免调用方误以为热加载成功。
     */
    private DataPackApplyResult applyAtRuntime(SimpleDataPackHandle handle, Path target) {
        Object manager;
        try {
            // Paper 的 DatapackManager 才能 refreshPacks / getPack / setEnabled。
            manager = PaperDatapacks.manager(plugin.getServer());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Spigot 26 只提供 Bukkit DataPackManager 与 Server#reloadData，
            // 没有 Paper 的包对象和启用方法；走独立的 Bukkit 兜底路径。
            return applyAtBukkitRuntime(handle, target, unavailable);
        }
        try {
            PaperDatapacks.refresh(manager);
            Object pack = PaperDatapacks.pack(manager, "file/" + handle.id());
            if (pack == null) {
                handle.status(DataPackStatus.RESTART_REQUIRED,
                        "copied to " + target + "; server did not discover file/" + handle.id()
                                + " after refreshPacks; restart required");
                return new DataPackApplyResult(DataPackStatus.RESTART_REQUIRED,
                        "copied to " + target + "; server did not discover file/" + handle.id()
                                + " after refreshPacks; restart required");
            }
            if (!PaperDatapacks.enabled(pack)) {
                PaperDatapacks.setEnabled(pack, true);
            }
            PaperDatapacks.reloadData(plugin.getServer());
            if (!PaperDatapacks.enabled(pack) && !isEnabled(handle.id())) {
                handle.status(DataPackStatus.RESTART_REQUIRED,
                        "copied to " + target + "; reloadData completed but file/" + handle.id()
                                + " is not enabled; restart required");
                return new DataPackApplyResult(DataPackStatus.RESTART_REQUIRED,
                        "copied to " + target + "; reloadData completed but file/" + handle.id()
                                + " is not enabled; restart required");
            }
            handle.status(DataPackStatus.ENABLED,
                    "copied to " + target + "; enabled and reloaded at runtime");
            return new DataPackApplyResult(DataPackStatus.ENABLED,
                    "copied to " + target + "; enabled and reloaded at runtime");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            handle.status(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; runtime reload unavailable on this server: "
                            + error.getMessage() + "; restart required");
            return new DataPackApplyResult(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; runtime reload unavailable on this server: "
                            + error.getMessage() + "; restart required");
        }
    }

    /**
     * Spigot 26 的运行期兜底：Bukkit 只暴露 DataPackManager 查询接口，
     * 没有 Paper 的 refreshPacks/getPack/setEnabled。这里调用
     * {@code Server#reloadData()} 让服务端重新扫描世界 datapacks，再用
     * Bukkit DataPackManager 确认目标包进入启用列表；必要时补发原版
     * {@code /datapack enable}。只有最终确认启用才报告 ENABLED。
     */
    private DataPackApplyResult applyAtBukkitRuntime(SimpleDataPackHandle handle, Path target,
                                                     Throwable unavailable) {
        try {
            PaperDatapacks.reloadData(plugin.getServer());
            if (isEnabled(handle.id())) {
                handle.status(DataPackStatus.ENABLED,
                        "copied to " + target + "; enabled and reloaded at runtime (Bukkit reloadData)");
                return new DataPackApplyResult(DataPackStatus.ENABLED,
                        "copied to " + target + "; enabled and reloaded at runtime (Bukkit reloadData)");
            }
            plugin.getServer().dispatchCommand(
                    plugin.getServer().getConsoleSender(),
                    "datapack enable \"file/" + handle.id() + "\"");
            if (isEnabled(handle.id())) {
                handle.status(DataPackStatus.ENABLED,
                        "copied to " + target + "; enabled and reloaded at runtime (Bukkit command)");
                return new DataPackApplyResult(DataPackStatus.ENABLED,
                        "copied to " + target + "; enabled and reloaded at runtime (Bukkit command)");
            }
            String reason = unavailable.getMessage();
            handle.status(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; Bukkit runtime reload unavailable"
                            + (reason == null ? "" : ": " + reason) + "; restart required");
            return new DataPackApplyResult(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; Bukkit runtime reload unavailable"
                            + (reason == null ? "" : ": " + reason) + "; restart required");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            handle.status(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; Bukkit runtime reload failed: "
                            + error.getMessage() + "; restart required");
            return new DataPackApplyResult(DataPackStatus.RESTART_REQUIRED,
                    "copied to " + target + "; Bukkit runtime reload failed: "
                            + error.getMessage() + "; restart required");
        }
    }

    @Override
    public boolean uninstall(String id) {
        if (!validId(id)) {
            return false;
        }
        Path staged = stagingRoot.resolve(id);
        if (!Files.isDirectory(staged)) {
            return false;
        }
        try {
            deleteRecursively(staged);
            deleteRecursively(worldDatapacks.resolve(id));
            return true;
        } catch (IOException error) {
            plugin.getLogger().warning("Failed to uninstall Octant datapack " + id + ": " + error.getMessage());
            return false;
        }
    }

    /**
     * 启动期启用 Octant 自己安装的包。
     *
     * <p>Spigot 不会像 Paper 那样自动启用新加入的世界数据包；需要在
     * {@code ServerLoadEvent} 后用原版 {@code /datapack enable} 补一次。
     * Paper 侧优先走 DatapackManager#setEnabled，Spigot 侧走控制台命令，
     * 最后都用 Bukkit DataPackManager 读取结果。</p>
     */
    public void enableInstalled() {
        if (!installToWorld || !plugin.getServer().isPrimaryThread()) {
            return;
        }
        for (DataPackHandle handle : packs()) {
            Path installed = worldDatapacks.resolve(handle.id());
            if (!Files.isDirectory(installed) || isEnabled(handle.id())) {
                continue;
            }
            if (!enableViaPaper(handle.id())) {
                plugin.getServer().dispatchCommand(
                        plugin.getServer().getConsoleSender(),
                        "datapack enable \"file/" + handle.id() + "\"");
            }
            if (isEnabled(handle.id())) {
                plugin.getLogger().info("Datapack enabled: " + handle.id());
            } else {
                plugin.getLogger().warning("Datapack installed but not enabled: " + handle.id()
                        + "; run /datapack enable \"file/" + handle.id() + "\" after startup");
            }
        }
    }

    private boolean enableViaPaper(String id) {
        try {
            Object manager = PaperDatapacks.manager(plugin.getServer());
            Object pack = PaperDatapacks.pack(manager, "file/" + id);
            if (pack == null) {
                return false;
            }
            if (!PaperDatapacks.enabled(pack)) {
                PaperDatapacks.setEnabled(pack, true);
            }
            return PaperDatapacks.enabled(pack);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 服务端是否已识别并启用该包。 */
    public boolean isEnabled(String id) {
        if (!validId(id)) {
            return false;
        }
        try {
            Object manager = PaperDatapacks.invoke(plugin.getServer(), "getDataPackManager");
            if (manager != null && bukkitEnabled(manager, id)) {
                return true;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // 更老的 Spigot 没有 Bukkit DataPackManager；继续尝试 Paper 反射。
        }
        try {
            Object manager = PaperDatapacks.manager(plugin.getServer());
            Object pack = PaperDatapacks.pack(manager, "file/" + id);
            return pack != null && PaperDatapacks.enabled(pack);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * Bukkit 的 {@code DataPackManager} 在 1.21.11 Spigot 已经存在；用反射访问
     * 是为了让同一份公共源码也能在 26 线 Paper API 下编译（26 线类型有差异）。
     */
    private boolean bukkitEnabled(Object manager, String id) throws ReflectiveOperationException {
        Method enabledPacks = manager.getClass().getMethod("getEnabledDataPacks", World.class);
        for (World world : plugin.getServer().getWorlds()) {
            Object packs = enabledPacks.invoke(manager, world);
            if (packs instanceof Iterable<?> iterable && containsPack(iterable, id, true)) {
                return true;
            }
        }
        Object packs = PaperDatapacks.invoke(manager, "getDataPacks");
        return packs instanceof Iterable<?> iterable && containsPack(iterable, id, false);
    }

    private static boolean containsPack(Iterable<?> packs, String id, boolean enabledOnly)
            throws ReflectiveOperationException {
        for (Object pack : packs) {
            if (matchesDatapack(pack, id) && (!enabledOnly || packEnabled(pack))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesDatapack(Object pack, String id) throws ReflectiveOperationException {
        Object key = PaperDatapacks.invoke(pack, "getKey");
        String keyValue = (String) PaperDatapacks.invoke(key, "getKey");
        String keyString = key.toString();
        return keyValue.equals(id)
                || keyValue.equals("file/" + id)
                || keyString.equals("file/" + id)
                || keyString.equals("minecraft:file/" + id)
                || keyString.endsWith("/" + id);
    }

    private static boolean packEnabled(Object pack) throws ReflectiveOperationException {
        return (Boolean) PaperDatapacks.invoke(pack, "isEnabled");
    }

    private DataPackHandle installSource(String id, DataPackSource source,
                                         int expectedFiles, long expectedBytes) {
        if (!validId(id)) {
            return failedHandle(id, stagingRoot.resolve(String.valueOf(id)), "invalid datapack id: " + id);
        }
        Path staged = stagingRoot.resolve(id);
        Path temp = null;
        try {
            Files.createDirectories(stagingRoot);
            temp = Files.createTempDirectory(stagingRoot, ".tmp-" + id + "-");
            source.writeTo(temp);
            validateRoot(temp);
            ValidationReport report = validator.validate(temp);
            if (!report.valid()) {
                throw new IOException(report.summary());
            }
            int files = countFiles(temp);
            long bytes = directoryBytes(temp);
            if (expectedFiles >= 0 && expectedFiles != files) {
                throw new IOException("file count changed during install: expected " + expectedFiles + ", got " + files);
            }
            if (expectedBytes >= 0 && expectedBytes != bytes) {
                throw new IOException("byte size changed during install: expected " + expectedBytes + ", got " + bytes);
            }
            if (files > maxFiles) {
                throw new IOException("datapack has too many files: " + files + " > " + maxFiles);
            }
            if (bytes > maxBytes) {
                throw new IOException("datapack is too large: " + bytes + " > " + maxBytes);
            }
            replaceDirectory(temp, staged);
            temp = null;
            return handle(id, staged, DataPackStatus.STAGED, "");
        } catch (IOException | RuntimeException error) {
            if (temp != null) {
                try {
                    deleteRecursively(temp);
                } catch (IOException cleanupError) {
                    plugin.getLogger().warning("Failed to clean temporary datapack " + id + ": "
                            + cleanupError.getMessage());
                }
            }
            return failedHandle(id, staged, error.getMessage());
        }
    }

    private DataPackStatus statusFor(String id) {
        if (isEnabled(id)) {
            return DataPackStatus.ENABLED;
        }
        if (Files.isDirectory(worldDatapacks.resolve(id))) {
            return DataPackStatus.DISABLED;
        }
        return DataPackStatus.STAGED;
    }

    private DataPackHandle handle(String id, Path staged, DataPackStatus status, String message) {
        SimpleDataPackHandle handle = new SimpleDataPackHandle(id, staged, () -> isEnabled(id));
        handle.status(status, message);
        Path installed = worldDatapacks.resolve(id);
        if (Files.isDirectory(installed)) {
            handle.installedPath(installed);
        }
        return handle;
    }

    private DataPackHandle failedHandle(String id, Path staged, String message) {
        SimpleDataPackHandle handle = new SimpleDataPackHandle(id, staged, () -> false);
        handle.status(DataPackStatus.FAILED, message);
        return handle;
    }

    private static void validateRoot(Path root) throws IOException {
        Path meta = root.resolve("pack.mcmeta");
        if (!Files.isRegularFile(meta)) {
            throw new IOException("pack.mcmeta is missing");
        }
        String content = Files.readString(meta, StandardCharsets.UTF_8).trim();
        if (!content.startsWith("{") || !content.contains("\"pack\"")) {
            throw new IOException("pack.mcmeta is not a valid JSON object");
        }
    }

    private static int countFiles(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            return (int) stream.filter(Files::isRegularFile).count();
        }
    }

    private static long directoryBytes(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).mapToLong(path -> {
                try {
                    return Files.size(path);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            }).sum();
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
    }

    private static long textBytes(java.util.Collection<String> values) {
        return values.stream().mapToLong(value -> value.getBytes(StandardCharsets.UTF_8).length).sum();
    }

    private static void replaceDirectory(Path source, Path target) throws IOException {
        if (Files.exists(target)) {
            deleteRecursively(target);
        }
        Files.createDirectories(target.getParent());
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target);
        }
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        if (!Files.isDirectory(source)) {
            throw new IOException("source is not a directory: " + source);
        }
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempDirectory(target.getParent(), ".tmp-" + target.getFileName() + "-");
        try (Stream<Path> stream = Files.walk(source)) {
            stream.forEach(path -> {
                try {
                    Path relative = source.relativize(path);
                    Path destination = temp.resolve(relative);
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(destination);
                    } else {
                        Files.createDirectories(destination.getParent());
                        Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } catch (UncheckedIOException error) {
            deleteRecursively(temp);
            throw error.getCause();
        }
        try {
            replaceDirectory(temp, target);
        } catch (IOException error) {
            deleteRecursively(temp);
            throw error;
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } catch (UncheckedIOException error) {
            throw error.getCause();
        }
    }

    private static boolean validId(String id) {
        return id != null && ID_PATTERN.matcher(id).matches();
    }

    /**
     * Paper 的 datapack API 通过反射访问。
     *
     * <p>Octant 现在以 Bukkit/Spigot 为运行基线，不能把 PlayPaper 的
     * {@code io.papermc.paper.datapack} 放进公共类路径。服务端不是 Paper 时，
     * 反射查不到 {@code Server#getDatapackManager}，调用方会收到
     * {@link DataPackStatus#RESTART_REQUIRED}，静态安装路径仍然可用。</p>
     */
    private static final class PaperDatapacks {

        private PaperDatapacks() {
        }

        static Object manager(Server server) throws ReflectiveOperationException {
            return invoke(server, "getDatapackManager");
        }

        static void refresh(Object manager) throws ReflectiveOperationException {
            PaperDatapacks.invoke(manager, "refreshPacks");
        }

        static Object pack(Object manager, String id) throws ReflectiveOperationException {
            return PaperDatapacks.invoke(manager, "getPack", String.class, id);
        }

        static boolean enabled(Object pack) throws ReflectiveOperationException {
            return (Boolean) PaperDatapacks.invoke(pack, "isEnabled");
        }

        static void setEnabled(Object pack, boolean enabled) throws ReflectiveOperationException {
            PaperDatapacks.invoke(pack, "setEnabled", boolean.class, enabled);
        }

        static void reloadData(Server server) throws ReflectiveOperationException {
            invoke(server, "reloadData");
        }

        private static Object invoke(Object target, String method, Class<?> parameterType, Object argument)
                throws ReflectiveOperationException {
            Method reflected = target.getClass().getMethod(method, parameterType);
            try {
                return reflected.invoke(target, argument);
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error fatal) {
                    throw fatal;
                }
                throw new ReflectiveOperationException(cause);
            }
        }

        private static Object invoke(Object target, String method) throws ReflectiveOperationException {
            Method reflected = target.getClass().getMethod(method);
            try {
                return reflected.invoke(target);
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error fatal) {
                    throw fatal;
                }
                throw new ReflectiveOperationException(cause);
            }
        }
    }

}

