package cc.wecraft.octant.internal.diag;

import cc.wecraft.octant.api.ApiVersion;
import cc.wecraft.octant.api.Capability;
import cc.wecraft.octant.api.CapabilityBus;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.ModuleId;
import cc.wecraft.octant.api.ModuleRegistry;
import cc.wecraft.octant.api.ModuleState;
import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.ServiceRegistry;
import cc.wecraft.octant.api.command.CommandContext;
import cc.wecraft.octant.api.command.CommandException;
import cc.wecraft.octant.api.command.CommandRegistration;
import cc.wecraft.octant.api.command.CommandService;
import cc.wecraft.octant.api.command.CommandSource;
import cc.wecraft.octant.api.command.CommandSpec;
import cc.wecraft.octant.api.command.CommandText;
import cc.wecraft.octant.api.command.SubcommandSpec;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.platform.PlatformProfile;
import cc.wecraft.octant.api.tx.TxStatus;
import cc.wecraft.octant.api.tx.TxStatusService;
import cc.wecraft.octant.command.OctantCommand;
import cc.wecraft.octant.internal.SimpleConfigService;
import cc.wecraft.octant.internal.stat.InMemoryDataService;
import cc.wecraft.octant.internal.tx.LedgerStore;
import cc.wecraft.octant.internal.tx.TxJournalHandle;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服主工具的纯 JVM 单测：不需要 Bukkit 服务器，用动态代理的 {@link OctantApi}
 * 替身与真实的 {@link SimpleConfigService} 临时目录，覆盖 doctor 各分支与
 * verdict 聚合、dump 的章节/脱敏/保留策略、flush 的调用与失败回报，以及
 * /octant doctor|dump|flush|reload 的命令输出与 reload 边界。
 */
class OctantDiagnosticsTest {

    private static final String OCTANT_YML = """
            schema-version: 1
            modules:
              kernel: true
              config: true
              data: true
              text: true
              tx: true
              economy: false
              display: false
            """;

    private static final String DATA_YML = """
            schema-version: 1
            module: data
            storage: sqlite
            cache:
              max-entries: 512
            """;

    private static final String TX_YML = """
            schema-version: 1
            module: tx
            ledger:
              enabled: true
              recovery: automatic
              journal:
                enabled: true
                mode: sync
            idempotency:
              enabled: true
            """;

    private static final String LIBS_REPORT_YML = """
            mode: online
            summary: libraries=2 downloaded=0
            fatal: ""
            libraries:
              - sqlite-jdbc:3.46.0
              - mysql-connector-j:9.1.0
            """;

    @TempDir
    Path tempDir;

    private Path dataFolder;
    private Logger logger;

    @BeforeEach
    void setUp() throws IOException {
        dataFolder = tempDir.resolve("plugins").resolve("Octant");
        Files.createDirectories(dataFolder);
        Files.createDirectories(tempDir.resolve("logs"));
        logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
    }

    // ------------------------------------------------------------------ doctor

    @Test
    void doctorPassesOnHealthyPaper() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        OctantDiagnostics.DoctorReport report = fixture.diagnostics().doctor();

        assertEquals("PASS", report.verdict());
        assertEquals(9, report.passes());
        assertEquals(0, report.warns());
        assertEquals(0, report.fails());
        assertEquals(List.of("platform", "java", "config", "modules", "capabilities",
                "libs", "data", "tx", "folder"),
                report.checks().stream().map(OctantDiagnostics.Check::id).toList());
        Map<String, OctantDiagnostics.Check> byId = byId(report);
        assertTrue(byId.get("platform").detail().contains("brand=Paper"));
        assertTrue(byId.get("platform").detail().contains("compat=false"));
        assertEquals("octant.yml schema=1 modules=5/7", byId.get("config").detail());
        assertTrue(byId.get("modules").detail().contains("enabled=4 failed=0"));
        assertTrue(byId.get("capabilities").detail().contains("core=true"));
        assertTrue(byId.get("capabilities").detail().contains("attribute_apply=true"));
        assertTrue(byId.get("capabilities").detail().contains("item_model=true"));
        assertEquals("mode=online fatal=none", byId.get("libs").detail());
        assertTrue(byId.get("data").detail().startsWith("backend=custom"));
        assertTrue(byId.get("tx").detail().contains("journal=mode:sync,snapshots:0"));
        assertTrue(byId.get("tx").detail().contains("open=0"));
    }

    @Test
    void doctorFlagsActionableProblems() {
        PlatformProfile profile = profile("v26", "26.2", 21, true, false, Set.of());
        Services services = new Services()
                .with(ConfigService.class, configsWithoutOctant())
                .with(TxStatusService.class, statusService(
                        new TxStatus(0, 0, 0, 0, 0, 2, 0, 0, true, "automatic")))
                .with(TxJournalHandle.class, new TxJournalHandle(null, "off"));
        Map<ModuleId, ModuleState> states = new LinkedHashMap<>();
        states.put(ModuleId.of("kernel"), ModuleState.ENABLED);
        states.put(ModuleId.of("stat"), ModuleState.FAILED);
        states.put(ModuleId.of("data"), ModuleState.FAILED);
        states.put(ModuleId.of("tx"), ModuleState.ENABLED);
        OctantApi api = api(profile, List.copyOf(states.keySet()), states,
                Set.of(Capability.KERNEL), services);
        OctantDiagnostics diagnostics = new OctantDiagnostics(api, dataFolder, "Paper", logger);

        OctantDiagnostics.DoctorReport report = diagnostics.doctor();
        Map<String, OctantDiagnostics.Check> byId = byId(report);

        assertEquals("FAIL", report.verdict());
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("platform").level());
        assertEquals(OctantDiagnostics.Level.FAIL, byId.get("java").level());
        assertTrue(byId.get("java").fix().contains("25"));
        assertEquals(OctantDiagnostics.Level.FAIL, byId.get("config").level());
        assertEquals(OctantDiagnostics.Level.FAIL, byId.get("modules").level());
        assertTrue(byId.get("modules").detail().contains("failed=stat,data"));
        assertEquals(OctantDiagnostics.Level.FAIL, byId.get("capabilities").level());
        assertEquals(OctantDiagnostics.Level.WARN, byId.get("libs").level());
        assertEquals(OctantDiagnostics.Level.FAIL, byId.get("data").level());
        assertEquals(OctantDiagnostics.Level.WARN, byId.get("tx").level());
        assertTrue(byId.get("tx").detail().contains("open=2"));
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("folder").level());
        assertFalse(byId.get("tx").fix().isBlank());
    }

    @Test
    void doctorSpigotWithoutLibsReportIsClean() throws IOException {
        Fixture fixture = healthyFixture("Spigot", false);
        OctantDiagnostics.DoctorReport report = fixture.diagnostics().doctor();
        Map<String, OctantDiagnostics.Check> byId = byId(report);
        assertEquals("PASS", report.verdict());
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("libs").level());
        assertTrue(byId.get("libs").detail().contains("mode=spigot-plugin-yml"));
        assertTrue(byId.get("platform").detail().contains("brand=Spigot"));
    }

    @Test
    void doctorWarnsWhenDataModuleDisabled() {
        PlatformProfile profile = profile("v121", "1.21.11", 21, false, false,
                Set.of(PlatformCapability.CORE, PlatformCapability.ATTRIBUTE_APPLY));
        Services services = new Services();
        Map<ModuleId, ModuleState> states = new LinkedHashMap<>();
        states.put(ModuleId.of("kernel"), ModuleState.ENABLED);
        states.put(ModuleId.of("data"), ModuleState.DISABLED);
        states.put(ModuleId.of("tx"), ModuleState.DISABLED);
        OctantApi api = api(profile, List.copyOf(states.keySet()), states,
                Set.of(Capability.KERNEL), services);
        OctantDiagnostics diagnostics = new OctantDiagnostics(api, dataFolder, "Spigot", logger);
        Map<String, OctantDiagnostics.Check> byId = byId(diagnostics.doctor());
        assertEquals(OctantDiagnostics.Level.WARN, byId.get("data").level());
        assertTrue(byId.get("data").detail().contains("data 模块未启用"));
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("tx").level());
        assertTrue(byId.get("tx").detail().contains("tx 未启用"));
    }

    // -------------------------------------------------------------- preflight

    @Test
    void preflightWarnsMissingBackupAndDoesNotCreateAnything() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        Path wal = dataFolder.resolve("data").resolve("octant.db-wal");
        Files.createDirectories(wal.getParent());
        Files.write(wal, new byte[0], java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        OctantDiagnostics diagnostics = new OctantDiagnostics(fixture.api(), dataFolder,
                "Paper", logger, clock, path -> 512L * 1024L * 1024L);

        OctantDiagnostics.PreflightReport report = diagnostics.preflight();
        Map<String, OctantDiagnostics.Check> byId = preflightById(report);

        assertEquals(List.of("folder", "disk", "wal", "backup"),
                report.checks().stream().map(OctantDiagnostics.Check::id).toList());
        assertEquals("WARN", report.verdict());
        assertEquals(3, report.passes());
        assertEquals(1, report.warns());
        assertEquals(0, report.fails());
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("folder").level());
        assertEquals("data-folder=writable", byId.get("folder").detail());
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("disk").level());
        assertTrue(byId.get("disk").detail().contains("minMiB=64"));
        assertEquals(OctantDiagnostics.Level.PASS, byId.get("wal").level());
        assertEquals("storage=sqlite wal-bytes=0 state=clean", byId.get("wal").detail());
        assertEquals(OctantDiagnostics.Level.WARN, byId.get("backup").level());
        assertEquals("latest=none state=missing", byId.get("backup").detail());
        assertFalse(byId.get("backup").fix().isBlank());
        assertFalse(Files.exists(tempDir.resolve("backups")), "预检不能创建备份目录");
        assertTrue(Files.isRegularFile(wal));
    }

    @Test
    void preflightPassesWithFreshBackupAndWarnsStaleOrInvalidManifest() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        writeManifest("octant-backup-paper-20261231-230000-aaaa", "2026-12-31T23:00:00Z");
        OctantDiagnostics diagnostics = new OctantDiagnostics(fixture.api(), dataFolder,
                "Paper", logger, clock, path -> 512L * 1024L * 1024L);

        OctantDiagnostics.PreflightReport fresh = diagnostics.preflight();
        assertEquals("PASS", fresh.verdict());
        assertEquals(4, fresh.passes());
        OctantDiagnostics.Check backup = preflightById(fresh).get("backup");
        assertEquals(OctantDiagnostics.Level.PASS, backup.level());
        assertTrue(backup.detail().contains("age-hours=1.0"));
        assertTrue(backup.detail().contains("max-age-hours=168"));
        assertTrue(backup.detail().endsWith("state=fresh"));

        // 超过 7 天：告警 stale，但仍不修改任何备份文件。
        Path freshDir = tempDir.resolve("backups").resolve("octant")
                .resolve("octant-backup-paper-20261231-230000-aaaa");
        writeManifest("octant-backup-paper-20261220-000000-bbbb", "2026-12-20T00:00:00Z");
        // 新鲜备份仍存在，最新一份仍是 fresh；删除新鲜备份后在旧备份上得到 stale。
        Files.delete(freshDir.resolve("manifest.json"));
        Files.delete(freshDir);
        OctantDiagnostics.PreflightReport staleReport = diagnostics.preflight();
        assertEquals("WARN", staleReport.verdict());
        OctantDiagnostics.Check staleOnly = preflightById(staleReport).get("backup");
        assertEquals(OctantDiagnostics.Level.WARN, staleOnly.level());
        assertTrue(staleOnly.detail().contains("state=stale"));
        assertTrue(staleOnly.detail().contains("max-age-hours=168"));

        // manifest 损坏（即使另有有效备份）也必须告警 invalid-manifest。
        Path broken = tempDir.resolve("backups").resolve("octant")
                .resolve("octant-backup-broken-20270101-000000-cccc");
        Files.createDirectories(broken);
        Files.writeString(broken.resolve("manifest.json"), "{not-json", StandardCharsets.UTF_8);
        OctantDiagnostics.PreflightReport invalid = diagnostics.preflight();
        OctantDiagnostics.Check invalidCheck = preflightById(invalid).get("backup");
        assertEquals(OctantDiagnostics.Level.WARN, invalidCheck.level());
        assertTrue(invalidCheck.detail().contains("invalid-manifest"));
        assertTrue(invalidCheck.detail().contains("octant-backup-broken-20270101-000000-cccc"));
    }

    @Test
    void preflightWarnsWalResidualAndSkipsWalForMysql() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        Path wal = dataFolder.resolve("data").resolve("octant.db-wal");
        Files.createDirectories(wal.getParent());
        Files.write(wal, new byte[128], java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        OctantDiagnostics diagnostics = new OctantDiagnostics(fixture.api(), dataFolder,
                "Paper", logger, clock, path -> 512L * 1024L * 1024L);

        OctantDiagnostics.Check residual = preflightById(diagnostics.preflight()).get("wal");
        assertEquals(OctantDiagnostics.Level.WARN, residual.level());
        assertTrue(residual.detail().contains("wal-bytes=128"));
        assertTrue(residual.detail().contains("files=1"));
        assertTrue(residual.detail().contains("state=residual"));
        assertTrue(residual.fix().contains("预检只告警不改数据"));
        assertEquals(128L, Files.size(wal), "预检不能清理或改写 WAL");

        Path dataYml = dataFolder.resolve("modules").resolve("data.yml");
        String text = Files.readString(dataYml, StandardCharsets.UTF_8)
                .replace("storage: sqlite", "storage: mysql");
        Files.writeString(dataYml, text, StandardCharsets.UTF_8);
        fixture.configs().reload();

        OctantDiagnostics.Check mysql = preflightById(diagnostics.preflight()).get("wal");
        assertEquals(OctantDiagnostics.Level.PASS, mysql.level());
        assertEquals("storage=mysql wal=not-applicable", mysql.detail());
    }

    @Test
    void preflightWarnsLowDiskUnknownDiskAndFailsMissingFolder() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        OctantDiagnostics low = new OctantDiagnostics(fixture.api(), dataFolder,
                "Paper", logger, clock, path -> 1024L * 1024L);
        OctantDiagnostics.PreflightReport lowReport = low.preflight();
        OctantDiagnostics.Check disk = preflightById(lowReport).get("disk");
        assertEquals(OctantDiagnostics.Level.WARN, disk.level());
        assertTrue(disk.detail().contains("usableMiB=1"));
        assertTrue(disk.detail().contains("minMiB=64"));
        assertTrue(disk.fix().contains("预检不会自动删除文件"));

        OctantDiagnostics unknown = new OctantDiagnostics(fixture.api(), dataFolder,
                "Paper", logger, clock, path -> {
                    throw new IOException("probe denied");
                });
        OctantDiagnostics.Check unknownDisk = preflightById(unknown.preflight()).get("disk");
        assertEquals(OctantDiagnostics.Level.WARN, unknownDisk.level());
        assertTrue(unknownDisk.detail().contains("usable=unknown"));
        assertTrue(unknownDisk.fix().contains("probe denied"));

        Files.delete(dataFolder.resolve("modules").resolve("data.yml"));
        Files.delete(dataFolder.resolve("modules").resolve("tx.yml"));
        Files.delete(dataFolder.resolve("octant.yml"));
        try (Stream<Path> walk = Files.walk(dataFolder)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
        OctantDiagnostics.PreflightReport missing = low.preflight();
        Map<String, OctantDiagnostics.Check> byId = preflightById(missing);
        assertEquals(OctantDiagnostics.Level.FAIL, byId.get("folder").level());
        assertEquals("data-folder=missing", byId.get("folder").detail());
        assertEquals("FAIL", missing.verdict());
        assertEquals(1, missing.fails());
    }

    @Test
    void octantPreflightCommandOutputsStableLinesAndStaysReadOnly() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        CommandSpec spec = OctantCommand.spec(fixture.api(), fixture.diagnostics());
        SubcommandSpec preflight = child(spec, "preflight");
        assertTrue(preflight.permission() == null, "preflight 继承根权限 octant.admin");
        List<String> out = new ArrayList<>();
        preflight.handler().execute(context(spec, List.of("preflight"), List.of(), out));
        assertEquals(1, out.size());
        String rendered = out.get(0).replaceAll("<[^>]+>", "");
        assertTrue(rendered.startsWith("Octant preflight"));
        assertTrue(rendered.contains("verdict=WARN"));
        assertTrue(rendered.contains("PASS="));
        assertTrue(rendered.contains("[PASS] folder"));
        assertTrue(rendered.contains("[PASS] disk"));
        assertTrue(rendered.contains("[PASS] wal"));
        assertTrue(rendered.contains("[WARN] backup"));
        assertTrue(rendered.contains("fix:"));
        assertFalse(Files.exists(tempDir.resolve("backups")));
    }

    private Path writeManifest(String directory, String capturedAt) throws IOException {
        Path dir = tempDir.resolve("backups").resolve("octant").resolve(directory);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("manifest.json"),
                "{\n  \"schemaVersion\": 1,\n  \"tool\": \"octant-backup\",\n  \"capturedAt\": \""
                        + capturedAt + "\"\n}\n", StandardCharsets.UTF_8);
        return dir;
    }

    private static Map<String, OctantDiagnostics.Check> preflightById(
            OctantDiagnostics.PreflightReport report) {
        Map<String, OctantDiagnostics.Check> map = new LinkedHashMap<>();
        for (OctantDiagnostics.Check check : report.checks()) {
            map.put(check.id(), check);
        }
        return map;
    }

    // -------------------------------------------------------------------- dump

    @Test
    void dumpWritesRedactedDiagnosticFile() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        Files.writeString(tempDir.resolve("logs").resolve("latest.log"), String.join("\n",
                "[00:00:00 INFO]: [Octant] Octant platform: line=v121 server=1.21.11",
                "[00:00:01 INFO]: [Octant] player 1.2.3.4 joined uuid " + uuid + " password=secret",
                "[00:00:02 INFO]: [OtherPlugin] nothing to see here",
                "[00:00:03 INFO]: [Octant] reading " + dataFolder.resolve("octant.yml"),
                ""), StandardCharsets.UTF_8);

        OctantDiagnostics.DumpResult result = fixture.diagnostics().dump();

        assertTrue(Files.isRegularFile(result.file()));
        assertEquals(result.file().getParent(), dataFolder.resolve("dumps"));
        assertTrue(result.relativeName().matches("dumps/octant-dump-[0-9]{8}-[0-9]{6}-[0-9]{3}\\.txt"));
        String content = Files.readString(result.file(), StandardCharsets.UTF_8);
        assertEquals(result.lines(), content.split("\n").length);
        assertEquals(result.bytes(), content.getBytes(StandardCharsets.UTF_8).length);

        assertTrue(content.startsWith("octant-dump: 1\ngenerated: "));
        assertTrue(content.contains("version: 1.3.0-test"));
        assertTrue(content.contains("api: 1.3.0"));
        assertTrue(content.contains("server: Paper 1.21.11"));
        assertTrue(content.contains("doctor: PASS passes=9 warns=0 fails=0"));
        assertTrue(content.contains("[doctor]\nPASS platform  line=v121 server=1.21.11 brand=Paper"));
        assertTrue(content.contains("[capabilities]\nKERNEL, COMMAND, CONFIG"));
        assertTrue(content.contains("[modules]\nkernel=ENABLED\nconfig=ENABLED"));
        assertTrue(content.contains("[config]"));
        assertTrue(content.contains("octant: schema=1 modules-enabled=5/7"));
        assertTrue(content.contains("modules/data: schema=1 module=data storage=sqlite cache.max-entries=512"));
        assertTrue(content.contains(" thread-check=warn"));
        assertTrue(content.contains("modules/tx: schema=1 module=tx ledger.enabled=true"));
        assertFalse(content.contains("libs/report: schema="), "库报告不进 [config] 段");
        assertTrue(content.contains("[libs]\nmode=online"));
        assertTrue(content.contains("fatal=none"));
        assertTrue(content.contains("library=sqlite-jdbc:3.46.0"));
        assertTrue(content.contains("[data]\nenabled=true\nbackend=custom"));
        assertTrue(content.contains("[tx]\nenabled=true\nledger=on recovery=automatic open=0"));
        assertTrue(content.contains("journal=mode:sync,snapshots:0"));
        assertTrue(content.contains("[log]\n"));
        assertTrue(content.contains("[Octant] Octant platform: line=v121 server=1.21.11"));
        assertTrue(content.contains("player <ip> joined uuid <uuid> password=<redacted>"));
        assertTrue(content.contains("reading <server>"));
        assertFalse(content.contains("nothing to see here"), "非 Octant 日志不应进诊断包");
        assertFalse(content.contains("1.2.3.4"));
        assertFalse(content.contains(uuid));
        assertFalse(content.contains("secret"));
        String root = tempDir.toAbsolutePath().toString();
        assertFalse(content.contains(root), "不能泄露服务器绝对路径");
        assertFalse(content.contains(root.replace('\\', '/')));
        assertFalse(content.toLowerCase().contains("mysql.host"));
        assertFalse(content.toLowerCase().contains("mysql.password"));
    }

    @Test
    void dumpPrunesOldFilesAndToleratesMissingLog() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        Path dumps = dataFolder.resolve("dumps");
        Files.createDirectories(dumps);
        for (int index = 0; index < 11; index++) {
            Files.writeString(dumps.resolve(String.format("octant-dump-20260101-000000-%03d.txt", index)),
                    "old", StandardCharsets.UTF_8);
        }

        fixture.diagnostics().dump();
        try (Stream<Path> stream = Files.list(dumps)) {
            List<String> names = stream.map(path -> path.getFileName().toString()).sorted().toList();
            assertEquals(10, names.size());
            assertFalse(names.contains("octant-dump-20260101-000000-000.txt"));
            assertFalse(names.contains("octant-dump-20260101-000000-001.txt"));
            assertTrue(names.stream().anyMatch(name -> name.startsWith("octant-dump-2027")
                    || !name.startsWith("octant-dump-20260101")));
        }

        Files.deleteIfExists(tempDir.resolve("logs").resolve("latest.log"));
        OctantDiagnostics.DumpResult result = fixture.diagnostics().dump();
        String content = Files.readString(result.file(), StandardCharsets.UTF_8);
        assertTrue(content.contains("[log]\n(logs/latest.log not found)"));
    }

    // ------------------------------------------------------------------- flush

    @Test
    void flushFlushesDataAndJournalAndReportsFailures() {
        InMemoryDataService data = new InMemoryDataService();
        LedgerStore store = new LedgerStore(tempDir.resolve("tx").resolve("journal"), logger, true);
        try (store) {
            Services services = new Services()
                    .with(DataService.class, data)
                    .with(TxJournalHandle.class, new TxJournalHandle(store, "async"));
            OctantApi api = api(healthyProfile(), List.of(), Map.of(), Set.of(), services);
            OctantDiagnostics diagnostics = new OctantDiagnostics(api, dataFolder, "Paper", logger);

            OctantDiagnostics.FlushResult result = diagnostics.flush();
            assertEquals(1, data.flushes());
            assertTrue(result.dataAttempted());
            assertEquals("ok", result.dataDetail());
            assertTrue(result.txAttempted());
            assertTrue(result.txDetail().startsWith("flushed(mode=async,snapshots=0)"));
            assertTrue(result.problems().isEmpty());
        }
    }

    @Test
    void flushReportsDataFailureAndDisabledComponents() {
        DataService failing = (DataService) Proxy.newProxyInstance(
                DataService.class.getClassLoader(), new Class<?>[]{DataService.class},
                (proxy, method, args) -> {
                    if ("flush".equals(method.getName())) {
                        throw new IllegalStateException("disk full");
                    }
                    return null;
                });
        Services services = new Services()
                .with(DataService.class, failing)
                .with(TxJournalHandle.class, new TxJournalHandle(null, "off"));
        OctantApi api = api(healthyProfile(), List.of(), Map.of(), Set.of(), services);
        OctantDiagnostics diagnostics = new OctantDiagnostics(api, dataFolder, "Paper", logger);

        OctantDiagnostics.FlushResult result = diagnostics.flush();
        assertEquals("failed:disk full", result.dataDetail());
        assertEquals("off", result.txDetail());
        assertTrue(result.txAttempted());
        assertEquals(1, result.problems().size());
        assertTrue(result.problems().get(0).contains("disk full"));

        OctantApi bare = api(healthyProfile(), List.of(), Map.of(), Set.of(), new Services());
        OctantDiagnostics.FlushResult empty =
                new OctantDiagnostics(bare, dataFolder, "Paper", logger).flush();
        assertFalse(empty.dataAttempted());
        assertFalse(empty.txAttempted());
        assertEquals("skipped", empty.dataDetail());
        assertEquals("skipped", empty.txDetail());
        assertEquals(1, empty.problems().size());
        assertTrue(empty.problems().get(0).contains("data 与 tx 均未启用"));
    }

    // ----------------------------------------------------------------- command

    @Test
    void octantCommandExposesDoctorDumpFlushAndReloadAllBoundary() throws IOException {
        Fixture fixture = healthyFixture("Paper", true);
        CommandSpec spec = OctantCommand.spec(fixture.api(), fixture.diagnostics());

        assertEquals("octant.admin", spec.permission());
        assertEquals(Set.of("doctor", "dump", "flush", "reload"),
                Set.copyOf(spec.subcommands().stream().map(sub -> sub.name())
                        .filter(name -> Set.of("doctor", "dump", "flush", "reload").contains(name)).toList()));
        assertTrue(child(spec, "doctor").permission() == null, "子命令继承根权限 octant.admin");
        assertTrue(child(spec, "dump").permission() == null);
        assertTrue(child(spec, "flush").permission() == null);
        CommandContext emptyArgs = context(spec, List.of("reload"), List.of(), new ArrayList<>());
        assertTrue(child(spec, "reload").completer()
                .complete(emptyArgs, "").containsAll(List.of("action", "craft", "all")));

        List<String> doctorOut = new ArrayList<>();
        child(spec, "doctor").handler()
                .execute(context(spec, List.of("doctor"), List.of(), doctorOut));
        assertEquals(1, doctorOut.size());
        String doctorRendered = doctorOut.get(0).replaceAll("<[^>]+>", "");
        assertTrue(doctorRendered.contains("verdict=PASS"));
        assertTrue(doctorRendered.contains("[PASS] platform"));
        assertTrue(doctorRendered.contains("[PASS] folder"));
        assertFalse(doctorRendered.contains("[FAIL]"));
        assertFalse(doctorRendered.contains("[WARN]"));

        List<String> flushOut = new ArrayList<>();
        child(spec, "flush").handler()
                .execute(context(spec, List.of("flush"), List.of(), flushOut));
        assertEquals(1, flushOut.size());
        assertTrue(flushOut.get(0).startsWith("flush: data=ok  tx-journal=flushed(mode=sync,snapshots=0)  took="));

        List<String> dumpOut = new ArrayList<>();
        child(spec, "dump").handler()
                .execute(context(spec, List.of("dump"), List.of(), dumpOut));
        assertEquals(1, dumpOut.size());
        assertTrue(dumpOut.get(0).matches(
                "dump: dumps/octant-dump-[0-9]{8}-[0-9]{6}-[0-9]{3}\\.txt  lines=\\d+  bytes=\\d+"));
        String relative = dumpOut.get(0).substring("dump: ".length()).split("  lines=")[0];
        assertTrue(Files.isRegularFile(dataFolder.resolve(relative)));

        List<String> reloadOut = new ArrayList<>();
        child(spec, "reload").handler()
                .execute(context(spec, List.of("reload"), List.of(), reloadOut));
        assertTrue(reloadOut.get(0).startsWith("reload: config=snapshot"));
        assertTrue(reloadOut.get(0).contains("需重启生效"));

        CommandException bad = assertThrows(CommandException.class, () ->
                child(spec, "reload").handler()
                        .execute(context(spec, List.of("reload"), List.of("data"), new ArrayList<>())));
        assertTrue(bad.getMessage().contains("只支持 reload"));
        assertTrue(bad.getMessage().contains("/octant flush"));

        List<String> reloadAllOut = new ArrayList<>();
        child(spec, "reload").handler()
                .execute(context(spec, List.of("reload"), List.of("all"), reloadAllOut));
        assertTrue(reloadAllOut.get(0).startsWith("reload all: config=snapshot"));
        assertTrue(reloadAllOut.get(0).contains("action=disabled"));
        assertTrue(reloadAllOut.get(0).contains("craft=disabled"));
        assertTrue(reloadAllOut.get(0).contains("需重启生效"));

        OctantApi failingApi = api(healthyProfile(), List.of(), Map.of(), Set.of(), new Services()
                .with(DataService.class, failingData()));
        Fixture failing = new Fixture(failingApi,
                new OctantDiagnostics(failingApi, dataFolder, "Paper", logger), null);
        List<String> failingOut = new ArrayList<>();
        CommandException flushFailed = assertThrows(CommandException.class, () ->
                child(specOf(failing), "flush").handler()
                        .execute(context(spec, List.of("flush"), List.of(), failingOut)));
        assertTrue(flushFailed.getMessage().contains("flush 未完成"));
        assertTrue(flushFailed.getMessage().contains("disk full"));
        assertTrue(flushFailed.getMessage().contains("data=failed:disk full"));
    }

    private static CommandSpec specOf(Fixture fixture) {
        return OctantCommand.spec(fixture.api(), fixture.diagnostics());
    }

    private static SubcommandSpec child(CommandSpec spec, String name) {
        return spec.subcommands().stream()
                .filter(sub -> sub.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing subcommand: " + name));
    }

    // ---------------------------------------------------------------- fixtures

    private static final class Services implements ServiceRegistry {

        private final Map<Class<?>, Object> values = new LinkedHashMap<>();

        private <T> Services with(Class<T> type, T value) {
            values.put(type, value);
            return this;
        }

        @Override
        public <T> void register(Class<T> type, T service) {
            values.put(type, service);
        }

        @Override
        public <T> void unregister(Class<T> type) {
            values.remove(type);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Optional<T> find(Class<T> type) {
            return Optional.ofNullable((T) values.get(type));
        }
    }

    private record Fixture(OctantApi api, OctantDiagnostics diagnostics, SimpleConfigService configs) {
    }

    private Fixture healthyFixture(String brand, boolean withLibsReport) throws IOException {
        Files.writeString(dataFolder.resolve("octant.yml"), OCTANT_YML, StandardCharsets.UTF_8);
        Files.createDirectories(dataFolder.resolve("modules"));
        Files.writeString(dataFolder.resolve("modules").resolve("data.yml"), DATA_YML, StandardCharsets.UTF_8);
        Files.writeString(dataFolder.resolve("modules").resolve("tx.yml"), TX_YML, StandardCharsets.UTF_8);
        if (withLibsReport) {
            Files.createDirectories(dataFolder.resolve("libs"));
            Files.writeString(dataFolder.resolve("libs").resolve("report.yml"),
                    LIBS_REPORT_YML, StandardCharsets.UTF_8);
        }
        SimpleConfigService configs = configService(dataFolder);
        configs.load("octant");
        configs.load("modules/data");
        configs.load("modules/tx");
        if (withLibsReport) {
            configs.load("libs/report");
        }

        Map<ModuleId, ModuleState> states = new LinkedHashMap<>();
        for (String id : List.of("kernel", "config", "data", "tx")) {
            states.put(ModuleId.of(id), ModuleState.ENABLED);
        }
        Services services = new Services()
                .with(ConfigService.class, configs)
                .with(DataService.class, new InMemoryDataService())
                .with(TxStatusService.class, statusService(
                        new TxStatus(0, 0, 0, 0, 0, 0, 0, 0, true, "automatic")))
                .with(TxJournalHandle.class, new TxJournalHandle(null, "sync"));
        Set<Capability> capabilities = Set.of(Capability.KERNEL, Capability.COMMAND,
                Capability.CONFIG, Capability.DATA, Capability.TX);
        OctantApi api = api(healthyProfile(), List.copyOf(states.keySet()), states, capabilities, services);
        return new Fixture(api, new OctantDiagnostics(api, dataFolder, brand, logger), configs);
    }

    private SimpleConfigService configsWithoutOctant() {
        return configService(dataFolder);
    }

    private SimpleConfigService configService(Path root) {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> {
                    if ("getLogger".equals(method.getName())) {
                        return logger;
                    }
                    return null;
                });
        return new SimpleConfigService(plugin, root);
    }

    private static PlatformProfile healthyProfile() {
        return profile("v121", "1.21.11", 21, false, false,
                Set.of(PlatformCapability.CORE, PlatformCapability.ATTRIBUTE_APPLY,
                        PlatformCapability.ITEM_MODEL));
    }

    private static PlatformProfile profile(String line, String serverVersion, int javaVersion,
                                           boolean compatible, boolean folia,
                                           Set<PlatformCapability> caps) {
        String fingerprint = "line=" + line + " server=" + serverVersion + " java=" + javaVersion
                + " compat=" + compatible + " folia=" + folia;
        String capabilityFingerprint = "core=" + caps.contains(PlatformCapability.CORE)
                + " attribute_apply=" + caps.contains(PlatformCapability.ATTRIBUTE_APPLY)
                + " item_model=" + caps.contains(PlatformCapability.ITEM_MODEL)
                + " native_dialog=" + caps.contains(PlatformCapability.NATIVE_DIALOG)
                + " display_interpolation=" + caps.contains(PlatformCapability.DISPLAY_INTERPOLATION);
        return (PlatformProfile) Proxy.newProxyInstance(
                PlatformProfile.class.getClassLoader(), new Class<?>[]{PlatformProfile.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "line" -> line;
                    case "serverVersion" -> serverVersion;
                    case "javaVersion" -> javaVersion;
                    case "compatible" -> compatible;
                    case "folia" -> folia;
                    case "capabilities" -> caps;
                    case "supports" -> args != null && args.length == 1 && caps.contains(args[0]);
                    case "capabilityFingerprint" -> capabilityFingerprint;
                    case "fingerprint" -> fingerprint;
                    case "toString" -> "FakePlatformProfile[" + fingerprint + "]";
                    case "hashCode" -> fingerprint.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static OctantApi api(PlatformProfile profile, List<ModuleId> order,
                                 Map<ModuleId, ModuleState> states,
                                 Set<Capability> capabilities, ServiceRegistry services) {
        ModuleRegistry modules = (ModuleRegistry) Proxy.newProxyInstance(
                ModuleRegistry.class.getClassLoader(), new Class<?>[]{ModuleRegistry.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "order" -> order;
                    case "state" -> states.getOrDefault((ModuleId) args[0], ModuleState.DISABLED);
                    case "isReady" -> states.get(args[0]) == ModuleState.ENABLED;
                    default -> null;
                });
        CapabilityBus bus = (CapabilityBus) Proxy.newProxyInstance(
                CapabilityBus.class.getClassLoader(), new Class<?>[]{CapabilityBus.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "has" -> args != null && args.length == 1 && capabilities.contains(args[0]);
                    case "get" -> null;
                    default -> null;
                });
        return (OctantApi) Proxy.newProxyInstance(
                OctantApi.class.getClassLoader(), new Class<?>[]{OctantApi.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "apiVersion" -> ApiVersion.of(1, 3, 0);
                    case "version" -> "1.3.0-test";
                    case "platform" -> profile;
                    case "modules" -> modules;
                    case "capabilities" -> bus;
                    case "services" -> services;
                    case "toString" -> "FakeOctantApi";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static TxStatusService statusService(TxStatus status) {
        return () -> status;
    }

    private static Map<String, OctantDiagnostics.Check> byId(OctantDiagnostics.DoctorReport report) {
        Map<String, OctantDiagnostics.Check> map = new LinkedHashMap<>();
        for (OctantDiagnostics.Check check : report.checks()) {
            map.put(check.id(), check);
        }
        return map;
    }

    private static DataService failingData() {
        return (DataService) Proxy.newProxyInstance(
                DataService.class.getClassLoader(), new Class<?>[]{DataService.class},
                (proxy, method, args) -> {
                    if ("flush".equals(method.getName())) {
                        throw new IllegalStateException("disk full");
                    }
                    return null;
                });
    }

    private static CommandContext context(CommandSpec spec, List<String> path,
                                          List<String> args, List<String> out) {
        CommandSource source = new CommandSource() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public boolean isPlayer() {
                return false;
            }

            @Override
            public UUID uniqueId() {
                return null;
            }

            @Override
            public boolean hasPermission(String permission) {
                return true;
            }

            @Override
            public boolean isOp() {
                return true;
            }

            @Override
            public void send(CommandText text) {
                out.add(text.value());
            }

            @Override
            public Object nativeSource() {
                return null;
            }
        };
        CommandService service = (CommandService) Proxy.newProxyInstance(
                CommandService.class.getClassLoader(), new Class<?>[]{CommandService.class},
                (proxy, method, methodArgs) -> null);
        CommandRegistration registration = (CommandRegistration) Proxy.newProxyInstance(
                CommandRegistration.class.getClassLoader(), new Class<?>[]{CommandRegistration.class},
                (proxy, method, methodArgs) -> switch (method.getName()) {
                    case "spec" -> spec;
                    case "owner" -> "test";
                    case "active" -> true;
                    default -> null;
                });
        return new CommandContext(source, service, registration, "octant", path, args);
    }
}
