package cc.wecraft.octant.internal.diag;

import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.ConfigException;
import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.ModuleState;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.platform.PlatformProfile;
import cc.wecraft.octant.api.tx.TxStatus;
import cc.wecraft.octant.api.tx.TxStatusService;
import cc.wecraft.octant.internal.SimpleConfigService;
import cc.wecraft.octant.internal.data.SimpleDataService;
import cc.wecraft.octant.internal.tx.TxJournalHandle;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 服主运维诊断：{@code /octant doctor}、{@code /octant preflight}、{@code /octant dump}、
 * {@code /octant flush} 的内核实现。
 *
 * <p>只依赖公开 API 与内核内部句柄（{@link SimpleConfigService}、
 * {@link SimpleDataService}、{@link TxJournalHandle}），不注册新服务、不改 API
 * 快照；Unit 测试可以完全不依赖 Bukkit 服务器，通过构造 {@link OctantApi}
 * 替身直接验证每一项检查与输出。</p>
 *
 * <p>脱敏口径：dump 永不写绝对路径（服务器根目录替换为 {@code <server>}）、
 * 永不写数据库口令/host（只写 backend 名与缓存上限）、日志里的 IPv4、UUID 与
 * {@code password=...} 值统一替换为占位符。</p>
 */
public final class OctantDiagnostics {

    /** dump 文件首行版本标记；解析脚本以它判断格式兼容。 */
    public static final String DUMP_SCHEMA = "1";

    /** 只读预检：数据目录所在分区最低可用空间告警线（64 MiB）。 */
    static final long MIN_FREE_BYTES = 64L * 1024 * 1024;
    /** 只读预检：最近冷备允许的最大年龄（7 天）。 */
    static final long MAX_BACKUP_AGE_SECONDS = 7L * 24L * 3600L;
    private static final long MAX_MANIFEST_BYTES = 32L * 1024 * 1024;
    private static final Pattern BACKUP_TOOL = Pattern.compile("\"tool\"\\s*:\\s*\"octant-backup\"");
    private static final Pattern BACKUP_SCHEMA = Pattern.compile("\"schemaVersion\"\\s*:\\s*1(?:\\s*[,}])");
    private static final Pattern BACKUP_CAPTURED = Pattern.compile("\"capturedAt\"\\s*:\\s*\"([^\"]+)\"");
    private static final String BACKUP_DIR_NAME = "octant-backup-";

    private static final int MAX_DUMP_FILES = 10;
    private static final int MAX_LOG_LINES = 40;
    private static final int MAX_LOG_LINE_LENGTH = 300;
    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");
    private static final Pattern UUID_TEXT = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern PASSWORD_VALUE = Pattern.compile("(?i)(password\\s*[=:]\\s*)(\\S+)");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);

    private final OctantApi api;
    private final Path dataFolder;
    private final String brand;
    private final Logger logger;
    private final Clock clock;
    private final DiskSpaceProbe diskProbe;

    public OctantDiagnostics(OctantApi api, Path dataFolder, String brand, Logger logger) {
        this(api, dataFolder, brand, logger, Clock.systemUTC(), OctantDiagnostics::systemUsableBytes);
    }

    /** 包内可见：只读预检测试可注入固定时钟与磁盘余量探针，不改变公开 API。 */
    OctantDiagnostics(OctantApi api, Path dataFolder, String brand, Logger logger,
                      Clock clock, DiskSpaceProbe diskProbe) {
        this.api = api;
        this.dataFolder = dataFolder.toAbsolutePath().normalize();
        this.brand = brand == null || brand.isBlank() ? "unknown" : brand;
        this.logger = logger;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.diskProbe = diskProbe == null ? OctantDiagnostics::systemUsableBytes : diskProbe;
    }

    /** 磁盘可用空间探针；测试可返回低余量或抛出 IOException。 */
    @FunctionalInterface
    interface DiskSpaceProbe {
        long usableBytes(Path path) throws IOException;
    }

    private static long systemUsableBytes(Path path) throws IOException {
        return Files.getFileStore(path).getUsableSpace();
    }

    // ------------------------------------------------------------------ doctor

    /** 运行全部自检项；顺序固定，便于探针与文档逐项对照。 */
    public DoctorReport doctor() {
        PlatformProfile platform = api.platform();
        List<Check> checks = new ArrayList<>();
        checks.add(checkPlatform(platform));
        checks.add(checkJava(platform));
        ConfigService configs = api.services().find(ConfigService.class).orElse(null);
        ConfigFile root = configs == null ? null : configs.get("octant");
        checks.add(checkConfig(configs, root));
        checks.add(checkModules());
        checks.add(checkCapabilities(platform));
        checks.add(checkLibs(configs));
        checks.add(checkData());
        checks.add(checkTx());
        checks.add(checkFolder());
        return new DoctorReport(checks);
    }

    private Check checkPlatform(PlatformProfile platform) {
        String line = platform.line();
        if (platform.folia()) {
            return new Check("platform", Level.FAIL,
                    "folia=true line=" + line,
                    "Octant 不支持 Folia（无区域调度实现），请换用 Paper 或 Spigot。");
        }
        if (!"v121".equals(line) && !"v26".equals(line)) {
            return new Check("platform", Level.FAIL,
                    "line=" + line + " server=" + platform.serverVersion(),
                    "未识别的版本线；请确认安装的是 mc1.21 或 mc26 构件。");
        }
        return new Check("platform", Level.PASS,
                "line=" + line + " server=" + platform.serverVersion()
                        + " brand=" + brand + " compat=" + platform.compatible(), "");
    }

    private Check checkJava(PlatformProfile platform) {
        int expected = "v26".equals(platform.line()) ? 25 : 21;
        int runtime = platform.javaVersion();
        if (runtime >= expected) {
            return new Check("java", Level.PASS,
                    "runtime=" + runtime + " expected>=" + expected, "");
        }
        return new Check("java", Level.FAIL,
                "runtime=" + runtime + " expected>=" + expected,
                "把服务端启动脚本的 Java 升级到 " + expected + " 或更高版本。");
    }

    private Check checkConfig(ConfigService configs, ConfigFile root) {
        if (configs == null) {
            return new Check("config", Level.FAIL,
                    "config 服务未注册",
                    "确认 octant.yml 设置 modules.config: true，并查看启动日志中的 Config 异常。");
        }
        if (root == null) {
            return new Check("config", Level.FAIL,
                    "octant.yml 未加载",
                    "确认 plugins/Octant/octant.yml 存在且为合法 YAML 后重启服务器。");
        }
        if (root.schemaVersion() != 1) {
            return new Check("config", Level.FAIL,
                    "octant.yml schema=" + root.schemaVersion() + "（期望 1）",
                    "按 docs/05-配置规范.md 迁移 schema-version，或从默认 octant.yml 重新合并。");
        }
        Map<String, Object> modules = root.getSection("modules");
        if (modules.isEmpty()) {
            return new Check("config", Level.WARN,
                    "octant.yml schema=1 modules=0/0",
                    "octant.yml 缺少 modules 段：缺省只会启用 kernel/config，请补回模块开关后重启。");
        }
        long enabled = modules.values().stream().filter(Boolean.TRUE::equals).count();
        return new Check("config", Level.PASS,
                "octant.yml schema=1 modules=" + enabled + "/" + modules.size(), "");
    }

    private Check checkModules() {
        int enabled = 0;
        List<String> failed = new ArrayList<>();
        for (ModuleId id : api.modules().order()) {
            ModuleState state = api.modules().state(id);
            if (state == ModuleState.ENABLED) {
                enabled++;
            } else if (state == ModuleState.FAILED) {
                failed.add(id.value());
            }
        }
        if (!failed.isEmpty()) {
            return new Check("modules", Level.FAIL,
                    "enabled=" + enabled + " failed=" + String.join(",", failed),
                    "查看启动日志中对应模块的失败堆栈，修复 modules/<id>.yml 或依赖后重启。");
        }
        return new Check("modules", Level.PASS,
                "enabled=" + enabled + " failed=0", "");
    }

    private Check checkCapabilities(PlatformProfile platform) {
        String fingerprint = platform.capabilityFingerprint();
        if (!platform.supports(PlatformCapability.CORE)) {
            return new Check("capabilities", Level.FAIL,
                    "core=false " + fingerprint,
                    "平台画像缺少 CORE 能力位，通常说明构件与平台线不匹配；请核对 mc1.21 / mc26 构件。");
        }
        return new Check("capabilities", Level.PASS, fingerprint, "");
    }

    private Check checkLibs(ConfigService configs) {
        if (configs == null) {
            return new Check("libs", Level.WARN,
                    "config 未就绪，无法读取 libs/report.yml",
                    "先修复 config 检查项，再复查库报告。");
        }
        ConfigFile report;
        try {
            report = libsReport(configs);
        } catch (ConfigException error) {
            return new Check("libs", Level.FAIL,
                    "libs/report.yml 解析失败: " + error.getMessage(),
                    "删除 plugins/Octant/libs/report.yml 后重启，让加载器重新生成；若仍失败请提 issue。");
        }
        if (report == null) {
            if (paperLike()) {
                return new Check("libs", Level.WARN,
                        "libs/report.yml 缺失（Paper 加载器应生成）",
                        "确认 Octant 经 Paper 插件加载器（paper-plugin.yml）启动，并检查 libs/libraries.yml。");
            }
            return new Check("libs", Level.PASS,
                    "mode=spigot-plugin-yml report=absent（Spigot 由 plugin.yml 托管库，属正常）", "");
        }
        String mode = report.getString("mode", "unknown");
        String fatal = report.getString("fatal", "");
        if (!fatal.isBlank()) {
            return new Check("libs", Level.FAIL,
                    "mode=" + mode + " fatal=" + fatal,
                    "查看 libs/report.yml 的失败项；离线环境改用离线库包，联网环境检查出网与镜像后重启。");
        }
        return new Check("libs", Level.PASS,
                "mode=" + mode + " fatal=none", "");
    }

    private Check checkData() {
        DataService data = api.services().find(DataService.class).orElse(null);
        if (data == null) {
            ModuleState state = api.modules().state(ModuleId.of("data"));
            if (state == ModuleState.FAILED) {
                return new Check("data", Level.FAIL,
                        "data 模块启用失败",
                        "检查 modules/data.yml 的 storage、sqlite 路径或 mysql 连接与账号权限，查看启动日志。");
            }
            return new Check("data", Level.WARN,
                    "data 模块未启用",
                    "stat/tx/work/craft 等持久化能力依赖 data；在 octant.yml 设置 modules.data: true 后重启。");
        }
        if (data instanceof SimpleDataService simple) {
            return new Check("data", Level.PASS,
                    "backend=" + backendOf(simple.description())
                            + " cache=" + simple.cacheSummary(), "");
        }
        return new Check("data", Level.PASS, "backend=custom cache=unknown", "");
    }

    private Check checkTx() {
        TxStatusService tx = api.services().find(TxStatusService.class).orElse(null);
        if (tx == null) {
            ModuleState state = api.modules().state(ModuleId.of("tx"));
            if (state == ModuleState.FAILED) {
                return new Check("tx", Level.FAIL,
                        "tx 模块启用失败",
                        "检查 modules/tx.yml 的 ledger/ticket/idempotency 配置；修复后重启。");
            }
            return new Check("tx", Level.PASS,
                    "tx 未启用（可选模块）", "");
        }
        TxStatus status = tx.status();
        TxJournalHandle handle = api.services().find(TxJournalHandle.class).orElse(null);
        String detail = "ledger=" + (status.ledgerPresent() ? "on" : "off")
                + " recovery=" + status.recovery()
                + " open=" + status.openHandles()
                + " tickets=" + status.tickets()
                + " idem=" + status.idempotencyClaims()
                + " journal=" + (handle == null
                ? "unknown" : "mode:" + handle.mode() + ",snapshots:" + handle.snapshots());
        if (status.openHandles() > 0) {
            return new Check("tx", Level.WARN, detail,
                    "存在未完成事务句柄：在线玩家重新登录会自动恢复；离线玩家上线后再复查，或由业务调用回滚清理。");
        }
        return new Check("tx", Level.PASS, detail, "");
    }

    private Check checkFolder() {
        if (Files.isDirectory(dataFolder) && Files.isWritable(dataFolder)) {
            return new Check("folder", Level.PASS, "data-folder=writable", "");
        }
        String state = Files.isDirectory(dataFolder) ? "not-writable" : "missing";
        return new Check("folder", Level.FAIL, "data-folder=" + state,
                "检查 plugins/Octant 目录权限与磁盘剩余空间后重启服务器。");
    }

    // --------------------------------------------------------------- preflight

    /**
     * 只读持久化预检：数据目录可写、磁盘余量、SQLite WAL/journal 残留、最近冷备新鲜度。
     *
     * <p>只读约束：不创建目录、不清理 WAL、不轮转备份；只通过文件属性与只读扫描得出
     * PASS/WARN/FAIL。固定 4 项顺序，便于探针与门禁逐项断言。不改变 {@code /octant doctor}
     * 原有 9 项输出与 {@code octant.yml} 默认行为。</p>
     */
    public PreflightReport preflight() {
        List<Check> checks = new ArrayList<>();
        checks.add(checkPreflightFolder());
        checks.add(checkPreflightDisk());
        checks.add(checkPreflightWal());
        checks.add(checkPreflightBackup());
        return new PreflightReport(checks);
    }

    private Check checkPreflightFolder() {
        if (Files.isDirectory(dataFolder) && Files.isWritable(dataFolder)) {
            return new Check("folder", Level.PASS, "data-folder=writable", "");
        }
        String state = Files.isDirectory(dataFolder) ? "not-writable" : "missing";
        return new Check("folder", Level.FAIL, "data-folder=" + state,
                "检查 plugins/Octant 目录权限并修复后重启服务器，再运行 /octant preflight。");
    }

    private Check checkPreflightDisk() {
        Path probePath = Files.isDirectory(dataFolder) ? dataFolder : dataFolder.getParent();
        long usable;
        try {
            if (probePath == null) {
                throw new IOException("缺少可探测的父目录");
            }
            usable = diskProbe.usableBytes(probePath);
        } catch (IOException | RuntimeException error) {
            return new Check("disk", Level.WARN,
                    "usable=unknown minMiB=" + (MIN_FREE_BYTES / (1024L * 1024L)),
                    "无法读取数据目录所在分区剩余空间（" + safeInline(messageOf(error))
                            + "）；请手动确认磁盘余量后再冷备。");
        }
        long usableMiB = Math.max(0L, usable) / (1024L * 1024L);
        if (usable < MIN_FREE_BYTES) {
            return new Check("disk", Level.WARN,
                    "usableMiB=" + usableMiB + " minMiB=" + (MIN_FREE_BYTES / (1024L * 1024L)),
                    "数据目录所在分区可用空间低于 64 MiB：先清理旧备份/日志或扩容再冷备；预检不会自动删除文件。");
        }
        return new Check("disk", Level.PASS,
                "usableMiB=" + usableMiB + " minMiB=" + (MIN_FREE_BYTES / (1024L * 1024L)), "");
    }

    private Check checkPreflightWal() {
        String storage = configuredStorage();
        if ("mysql".equals(storage)) {
            return new Check("wal", Level.PASS, "storage=mysql wal=not-applicable", "");
        }
        String label = storage.isBlank() ? "sqlite" : storage;
        if (!Files.isDirectory(dataFolder)) {
            return new Check("wal", Level.PASS,
                    "storage=" + label + " wal-bytes=0 state=clean", "");
        }
        long residualBytes = 0L;
        int residualFiles = 0;
        String first = "";
        try (Stream<Path> stream = Files.walk(dataFolder, 8)) {
            for (Path path : stream.filter(Files::isRegularFile).toList()) {
                String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!name.endsWith("-wal") && !name.endsWith("-journal")) {
                    continue;
                }
                long size;
                try {
                    size = Files.size(path);
                } catch (IOException error) {
                    continue;
                }
                if (size > 0) {
                    residualBytes += size;
                    residualFiles++;
                    if (first.isEmpty()) {
                        first = dataFolder.relativize(path).toString().replace('\\', '/');
                    }
                }
            }
        } catch (IOException | UncheckedIOException error) {
            return new Check("wal", Level.WARN,
                    "storage=" + label + " wal=unreadable",
                    "读取 SQLite WAL/journal 状态失败（" + safeInline(messageOf(error))
                            + "）；先确认 plugins/Octant 权限与目录完整性，不要热拷 data/。");
        }
        if (residualBytes > 0) {
            return new Check("wal", Level.WARN,
                    "storage=" + label + " wal-bytes=" + residualBytes
                            + " files=" + residualFiles + " first=" + safeInline(first) + " state=residual",
                    "检测到非空 SQLite WAL/journal 残留：可能服务器仍在运行或未正常停服；"
                            + "先 /octant flush 并安全 stop，待 checkpoint 后再做冷备；不要热拷 data/，预检只告警不改数据。");
        }
        return new Check("wal", Level.PASS,
                "storage=" + label + " wal-bytes=0 state=clean", "");
    }

    private Check checkPreflightBackup() {
        Path root = serverRoot();
        Path backupRoot = root == null ? null : root.resolve("backups").resolve("octant");
        if (backupRoot == null || !Files.isDirectory(backupRoot)) {
            return new Check("backup", Level.WARN, "latest=none state=missing",
                    "未发现 cold backup（backups/octant/）：先安全停服，再运行 python tools/octant-backup.py backup --server-dir <服务器目录>；预检只告警不会创建或修改备份。");
        }
        List<Path> candidates;
        try (Stream<Path> stream = Files.list(backupRoot)) {
            candidates = stream.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith(BACKUP_DIR_NAME))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException error) {
            return new Check("backup", Level.WARN, "latest=unknown state=unreadable",
                    "无法列出 backups/octant/（" + safeInline(messageOf(error))
                            + "）；请检查目录权限，预检不会修改备份。");
        }
        Path latest = null;
        Instant latestAt = null;
        String invalid = "";
        for (Path candidate : candidates) {
            Path manifest = candidate.resolve("manifest.json");
            if (!Files.isRegularFile(manifest)) {
                if (invalid.isEmpty()) {
                    invalid = candidate.getFileName() + ":missing-manifest";
                }
                continue;
            }
            try {
                if (Files.size(manifest) > MAX_MANIFEST_BYTES) {
                    if (invalid.isEmpty()) {
                        invalid = candidate.getFileName() + ":manifest-too-large";
                    }
                    continue;
                }
                String text = Files.readString(manifest, StandardCharsets.UTF_8);
                if (!BACKUP_TOOL.matcher(text).find() || !BACKUP_SCHEMA.matcher(text).find()) {
                    if (invalid.isEmpty()) {
                        invalid = candidate.getFileName() + ":unsupported-manifest";
                    }
                    continue;
                }
                Matcher matcher = BACKUP_CAPTURED.matcher(text);
                if (!matcher.find()) {
                    if (invalid.isEmpty()) {
                        invalid = candidate.getFileName() + ":missing-capturedAt";
                    }
                    continue;
                }
                Instant captured = OffsetDateTime.parse(matcher.group(1)).toInstant();
                if (latestAt == null || captured.isAfter(latestAt)) {
                    latestAt = captured;
                    latest = candidate;
                }
            } catch (DateTimeParseException | IOException error) {
                if (invalid.isEmpty()) {
                    invalid = candidate.getFileName() + ":invalid-manifest";
                }
            }
        }
        if (!invalid.isEmpty()) {
            return new Check("backup", Level.WARN, "latest=" + safeInline(invalid) + " state=invalid-manifest",
                    "最近备份 manifest.json 缺失或不可识别：运行 python tools/octant-backup.py verify <备份目录> 定位后再重新冷备；预检不改数据。");
        }
        if (latest == null || latestAt == null) {
            return new Check("backup", Level.WARN, "latest=none state=missing",
                    "未发现可识别的 Octant 冷备（backups/octant/octant-backup-*）：先安全停服，再运行 python tools/octant-backup.py backup --server-dir <服务器目录>。");
        }
        long ageSeconds = Math.max(0L, clock.instant().getEpochSecond() - latestAt.getEpochSecond());
        String ageHours = String.format(Locale.ROOT, "%.1f", ageSeconds / 3600.0);
        String maxHours = Long.toString(MAX_BACKUP_AGE_SECONDS / 3600L);
        if (ageSeconds > MAX_BACKUP_AGE_SECONDS) {
            return new Check("backup", Level.WARN,
                    "latest=" + latest.getFileName() + " age-hours=" + ageHours
                            + " max-age-hours=" + maxHours + " state=stale",
                    "最近冷备已超过 7 天：安全停服后运行 python tools/octant-backup.py backup --server-dir <服务器目录> 生成新的可校验冷备；预检不自动删除旧备份。");
        }
        return new Check("backup", Level.PASS,
                "latest=" + latest.getFileName() + " age-hours=" + ageHours
                        + " max-age-hours=" + maxHours + " state=fresh", "");
    }

    private String configuredStorage() {
        ConfigService configs = api.services().find(ConfigService.class).orElse(null);
        if (configs == null) {
            return "sqlite";
        }
        ConfigFile data = configs.get("modules/data");
        if (data == null) {
            try {
                data = configs.load("modules/data");
            } catch (RuntimeException error) {
                data = null;
            }
        }
        if (data == null) {
            return "sqlite";
        }
        String storage = data.getString("storage", "sqlite");
        return storage == null || storage.isBlank() ? "sqlite" : storage.trim().toLowerCase(Locale.ROOT);
    }

    // -------------------------------------------------------------------- dump

    /** 生成一份脱敏诊断包并写入 {@code plugins/Octant/dumps/}，最多保留 10 份。 */
    public DumpResult dump() throws IOException {
        Instant now = Instant.now();
        DoctorReport report = doctor();
        ConfigService configs = api.services().find(ConfigService.class).orElse(null);
        List<String> lines = new ArrayList<>();
        lines.add("octant-dump: " + DUMP_SCHEMA);
        lines.add("generated: " + DateTimeFormatter.ISO_INSTANT.format(now));
        lines.add("version: " + api.version());
        lines.add("api: " + api.apiVersion());
        lines.add("server: " + brand + " " + api.platform().serverVersion());
        lines.add("platform: " + api.platform().fingerprint());
        lines.add("platform-capabilities: " + api.platform().capabilityFingerprint());
        lines.add("doctor: " + report.verdict() + " passes=" + report.passes()
                + " warns=" + report.warns() + " fails=" + report.fails());
        lines.add("");
        lines.add("[doctor]");
        for (Check check : report.checks()) {
            lines.add(check.level() + " " + check.id() + "  " + check.detail()
                    + (check.fix().isBlank() ? "" : "  fix=" + check.fix()));
        }
        lines.add("");
        lines.add("[capabilities]");
        lines.add(capabilityList());
        lines.add("");
        lines.add("[modules]");
        for (ModuleId id : api.modules().order()) {
            lines.add(id.value() + "=" + api.modules().state(id));
        }
        lines.add("");
        lines.add("[config]");
        appendConfigSection(lines, configs);
        lines.add("");
        lines.add("[libs]");
        appendLibsSection(lines, configs);
        lines.add("");
        lines.add("[data]");
        appendDataSection(lines);
        lines.add("");
        lines.add("[tx]");
        appendTxSection(lines);
        lines.add("");
        lines.add("[log]");
        appendLogSection(lines);

        String content = String.join("\n", lines) + "\n";
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Path directory = dataFolder.resolve("dumps");
        Files.createDirectories(directory);
        Path file = directory.resolve("octant-dump-" + FILE_STAMP.format(now) + ".txt");
        Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        pruneDumps(directory);
        return new DumpResult(file, "dumps/" + file.getFileName(), lines.size(), bytes.length);
    }

    private String capabilityList() {
        List<String> names = new ArrayList<>();
        for (Capability capability : Capability.values()) {
            if (api.capabilities().has(capability)) {
                names.add(capability.name());
            }
        }
        return names.isEmpty() ? "(none)" : String.join(", ", names);
    }

    private void appendConfigSection(List<String> lines, ConfigService configs) {
        if (configs == null) {
            lines.add("config=unavailable");
            return;
        }
        boolean any = false;
        if (configs instanceof SimpleConfigService simple) {
            for (String name : simple.loadedNames()) {
                if ("libs/report".equals(name)) {
                    continue;
                }
                ConfigFile file = simple.get(name);
                if (file != null) {
                    lines.add(describeConfig(file));
                    any = true;
                }
            }
        } else {
            ConfigFile root = configs.get("octant");
            if (root != null) {
                lines.add(describeConfig(root));
                any = true;
            }
        }
        if (!any) {
            lines.add("config=none");
        }
    }

    private String describeConfig(ConfigFile file) {
        StringBuilder line = new StringBuilder(file.name())
                .append(": schema=").append(file.schemaVersion());
        String module = file.module();
        if (module != null && !module.isBlank()) {
            line.append(" module=").append(module);
        }
        switch (file.name()) {
            case "octant" -> {
                Map<String, Object> modules = file.getSection("modules");
                long enabled = modules.values().stream().filter(Boolean.TRUE::equals).count();
                line.append(" modules-enabled=").append(enabled).append('/').append(modules.size());
            }
            case "modules/data" -> line.append(" storage=").append(file.getString("storage", "sqlite"))
                    .append(" cache.max-entries=").append(file.getInt("cache.max-entries", 1024))
                    .append(" sqlite.journal-mode=").append(file.getString("sqlite.journal-mode", "WAL"))
                    .append(" mysql.use-ssl=").append(file.getBoolean("mysql.use-ssl", false))
                    .append(" thread-check=").append(file.getString("thread-check", "warn"));
            case "modules/tx" -> line.append(" ledger.enabled=").append(file.getBoolean("ledger.enabled", true))
                    .append(" ledger.recovery=").append(file.getString("ledger.recovery", "automatic"))
                    .append(" ledger.journal.enabled=")
                    .append(file.getBoolean("ledger.journal.enabled", true))
                    .append(" ledger.journal.mode=")
                    .append(file.getString("ledger.journal.mode", "sync"))
                    .append(" idempotency.enabled=")
                    .append(file.getBoolean("idempotency.enabled", true));
            default -> {
                // 其余配置只输出名称、schema 与 module，避免把业务内容带进诊断包。
            }
        }
        return line.toString();
    }

    private void appendLibsSection(List<String> lines, ConfigService configs) {
        if (configs == null) {
            lines.add("report=unavailable");
            return;
        }
        ConfigFile report;
        try {
            report = libsReport(configs);
        } catch (ConfigException error) {
            lines.add("report=invalid: " + safeInline(error.getMessage()));
            return;
        }
        if (report == null) {
            lines.add("report=absent mode=" + (paperLike() ? "missing" : "spigot-plugin-yml"));
            return;
        }
        try {
            lines.add("mode=" + report.getString("mode", "unknown"));
            lines.add("summary=" + safeInline(report.getString("summary", "")));
            String fatal = report.getString("fatal", "");
            lines.add("fatal=" + (fatal.isBlank() ? "none" : safeInline(fatal)));
            for (String library : report.getStringList("libraries")) {
                lines.add("library=" + safeInline(library));
            }
        } catch (RuntimeException error) {
            lines.add("report=invalid: " + safeInline(error.getMessage()));
        }
    }

    private void appendDataSection(List<String> lines) {
        DataService data = api.services().find(DataService.class).orElse(null);
        if (data == null) {
            lines.add("enabled=false");
            return;
        }
        lines.add("enabled=true");
        if (data instanceof SimpleDataService simple) {
            lines.add("backend=" + backendOf(simple.description()));
            lines.add("cache=" + safeInline(simple.cacheSummary()));
        } else {
            lines.add("backend=custom");
        }
    }

    private void appendTxSection(List<String> lines) {
        TxStatusService tx = api.services().find(TxStatusService.class).orElse(null);
        if (tx == null) {
            lines.add("enabled=false");
            return;
        }
        TxStatus status = tx.status();
        lines.add("enabled=true");
        lines.add("ledger=" + (status.ledgerPresent() ? "on" : "off")
                + " recovery=" + status.recovery()
                + " open=" + status.openHandles()
                + " tickets=" + status.tickets()
                + " idempotency=" + status.idempotencyClaims());
        TxJournalHandle handle = api.services().find(TxJournalHandle.class).orElse(null);
        lines.add("journal=" + (handle == null
                ? "unknown" : "mode:" + handle.mode() + ",snapshots:" + handle.snapshots()));
        lines.add("counters: begin=" + status.begins()
                + " settle=" + status.settles()
                + " commit=" + status.commits()
                + " rollback=" + status.rollbacks()
                + " fail=" + status.failures());
    }

    private void appendLogSection(List<String> lines) {
        Path serverRoot = serverRoot();
        Path logFile = serverRoot == null ? null
                : serverRoot.resolve("logs").resolve("latest.log");
        if (logFile == null || !Files.isRegularFile(logFile)) {
            lines.add("(logs/latest.log not found)");
            return;
        }
        Deque<String> recent = new ArrayDeque<>();
        String rootText = serverRoot.toString();
        try (BufferedReader reader = Files.newBufferedReader(logFile, StandardCharsets.UTF_8)) {
            String raw;
            while ((raw = reader.readLine()) != null) {
                if (!raw.toLowerCase(Locale.ROOT).contains("octant")) {
                    continue;
                }
                if (recent.size() == MAX_LOG_LINES) {
                    recent.removeFirst();
                }
                recent.addLast(sanitizeLogLine(raw, rootText));
            }
        } catch (IOException error) {
            lines.add("(failed to read logs/latest.log: " + safeInline(error.getMessage()) + ")");
            return;
        }
        if (recent.isEmpty()) {
            lines.add("(no Octant log lines)");
            return;
        }
        lines.addAll(recent);
    }

    private String sanitizeLogLine(String raw, String serverRootText) {
        String value = raw;
        if (value.length() > MAX_LOG_LINE_LENGTH) {
            value = value.substring(0, MAX_LOG_LINE_LENGTH) + "…";
        }
        if (!serverRootText.isEmpty()) {
            value = value.replace(serverRootText, "<server>");
            value = value.replace(serverRootText.replace('\\', '/'), "<server>");
        }
        value = value.replace(dataFolder.toString(), "<octant>");
        value = value.replace(dataFolder.toString().replace('\\', '/'), "<octant>");
        value = IPV4.matcher(value).replaceAll("<ip>");
        value = UUID_TEXT.matcher(value).replaceAll("<uuid>");
        value = PASSWORD_VALUE.matcher(value).replaceAll("$1<redacted>");
        return value;
    }

    private void pruneDumps(Path directory) {
        try (Stream<Path> stream = Files.list(directory)) {
            List<Path> dumps = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("octant-dump-") && name.endsWith(".txt");
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
            int excess = dumps.size() - MAX_DUMP_FILES;
            for (int index = 0; index < excess; index++) {
                try {
                    Files.deleteIfExists(dumps.get(index));
                } catch (IOException error) {
                    if (logger != null) {
                        logger.warning("Failed to prune old Octant dump: " + dumps.get(index).getFileName());
                    }
                }
            }
        } catch (IOException error) {
            if (logger != null) {
                logger.warning("Failed to list Octant dumps directory: " + error.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------- flush

    /**
     * 同步刷新 data 写队列与 tx journal。
     *
     * <p>data 的 {@code flush()} 是数据域级屏障；tx journal 只有 async 模式需要
     * 等待后台队列。返回结构化结果，由命令层决定是否抛 {@code CommandException}。</p>
     */
    public FlushResult flush() {
        long start = System.nanoTime();
        List<String> problems = new ArrayList<>();
        boolean dataAttempted = false;
        String dataDetail = "skipped";
        DataService data = api.services().find(DataService.class).orElse(null);
        if (data != null) {
            dataAttempted = true;
            try {
                data.flush();
                dataDetail = "ok";
            } catch (RuntimeException error) {
                dataDetail = "failed:" + safeInline(messageOf(error));
                problems.add("data flush 失败: " + messageOf(error));
            }
        }
        boolean txAttempted = false;
        String txDetail = "skipped";
        TxJournalHandle handle = api.services().find(TxJournalHandle.class).orElse(null);
        if (handle != null) {
            txAttempted = true;
            if ("off".equals(handle.mode())) {
                txDetail = "off";
            } else {
                try {
                    handle.flush();
                    txDetail = "flushed(mode=" + handle.mode()
                            + ",snapshots=" + handle.snapshots() + ")";
                } catch (RuntimeException error) {
                    txDetail = "failed:" + safeInline(messageOf(error));
                    problems.add("tx journal flush 失败: " + messageOf(error));
                }
            }
        }
        if (!dataAttempted && !txAttempted) {
            problems.add("data 与 tx 均未启用，没有可刷新的写入队列");
        }
        long millis = (System.nanoTime() - start) / 1_000_000L;
        return new FlushResult(dataAttempted, dataDetail, txAttempted, txDetail,
                millis, List.copyOf(problems));
    }

    // ----------------------------------------------------------------- helpers

    private ConfigFile libsReport(ConfigService configs) {
        ConfigFile cached = configs.get("libs/report");
        if (cached != null) {
            return cached;
        }
        Path reportPath = dataFolder.resolve("libs").resolve("report.yml");
        if (!Files.isRegularFile(reportPath)) {
            return null;
        }
        return configs.load("libs/report");
    }

    private boolean paperLike() {
        String normalized = brand.toLowerCase(Locale.ROOT);
        return normalized.contains("paper") || normalized.contains("purpur");
    }

    private Path serverRoot() {
        Path parent = dataFolder.getParent();
        if (parent == null) {
            return null;
        }
        return parent.getParent();
    }

    private static String backendOf(String description) {
        String value = description == null ? "" : description.toLowerCase(Locale.ROOT);
        if (value.startsWith("mysql")) {
            return "mysql";
        }
        if (value.startsWith("sqlite")) {
            return "sqlite";
        }
        return "custom";
    }

    private static String messageOf(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private static String safeInline(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\r', ' ').replace('\n', ' ');
    }

    // ------------------------------------------------------------------ records

    /** 单项检查结果等级。 */
    public enum Level {
        PASS, WARN, FAIL
    }

    /** 一项自检：ID 稳定用于脚本/文档检索，detail 为一行业绩，fix 仅非 PASS 时有意义。 */
    public record Check(String id, Level level, String detail, String fix) {
        public Check {
            if (fix == null) {
                fix = "";
            }
        }
    }

    /** 自检报告；verdict 规则：有 FAIL → FAIL，有 WARN → WARN，否则 PASS。 */
    public record DoctorReport(List<Check> checks) {

        public DoctorReport {
            checks = List.copyOf(checks);
        }

        public int passes() {
            return count(Level.PASS);
        }

        public int warns() {
            return count(Level.WARN);
        }

        public int fails() {
            return count(Level.FAIL);
        }

        private int count(Level level) {
            int total = 0;
            for (Check check : checks) {
                if (check.level() == level) {
                    total++;
                }
            }
            return total;
        }

        public String verdict() {
            if (fails() > 0) {
                return "FAIL";
            }
            return warns() > 0 ? "WARN" : "PASS";
        }
    }

    /** 诊断包写入结果；relativeName 相对 plugins/Octant，可直接贴给支持人员。 */
    public record DumpResult(Path file, String relativeName, int lines, int bytes) {
    }

    /** 只读预检报告；verdict 规则与 doctor 一致：有 FAIL → FAIL，有 WARN → WARN，否则 PASS。 */
    public record PreflightReport(List<Check> checks) {

        public PreflightReport {
            checks = List.copyOf(checks);
        }

        public int passes() {
            return count(Level.PASS);
        }

        public int warns() {
            return count(Level.WARN);
        }

        public int fails() {
            return count(Level.FAIL);
        }

        private int count(Level level) {
            int total = 0;
            for (Check check : checks) {
                if (check.level() == level) {
                    total++;
                }
            }
            return total;
        }

        public String verdict() {
            if (fails() > 0) {
                return "FAIL";
            }
            return warns() > 0 ? "WARN" : "PASS";
        }
    }

    /** 刷新结果；dataDetail 为 ok/failed:…/skipped，txDetail 为 flushed(…)/off/failed:…/skipped。 */
    public record FlushResult(boolean dataAttempted, String dataDetail,
                              boolean txAttempted, String txDetail,
                              long millis, List<String> problems) {

        public FlushResult {
            problems = List.copyOf(problems);
        }
    }
}
