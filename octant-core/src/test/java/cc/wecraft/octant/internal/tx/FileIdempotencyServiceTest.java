package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.Claim;
import cc.wecraft.octant.api.tx.ClaimState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileIdempotencyService} 单测：文件版幂等标记的认领、完成、释放、
 * 过期重领、purge 规则、跨实例重载与落盘失败降级。
 */
class FileIdempotencyServiceTest {

    @TempDir
    Path dir;

    private Path file;
    private Logger logger;
    private List<LogRecord> logs;

    @BeforeEach
    void setUp() {
        file = dir.resolve("tx/idempotency.yml");
        logs = new ArrayList<>();
        logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
    }

    private static void awaitUntil(long epochMillis) {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < epochMillis && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(System.currentTimeMillis() >= epochMillis, "等待标记过期超时");
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    // ── 基本生命周期 ──────────────────────────────────────────────────────────

    @Test
    void claimPersistsToYamlAndBlocksWhileActive() throws IOException {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);

        assertTrue(service.claim("shop", "order-1", 60_000L));
        assertEquals(1, service.size());
        assertFalse(service.claim("shop", "order-1", 60_000L), "未过期的 CLAIMED 不可重复认领");

        Claim claim = service.find("shop", "order-1").orElseThrow();
        assertEquals("shop", claim.scope());
        assertEquals("order-1", claim.key());
        assertEquals(ClaimState.CLAIMED, claim.state());
        assertTrue(claim.claimedAt() > 0);
        assertEquals(claim.claimedAt() + 60_000L, claim.expiresAt());
        assertTrue(claim.expired(claim.expiresAt()), "到期时刻本身即视为过期");
        assertFalse(claim.expired(claim.expiresAt() - 1));

        String content = Files.readString(file);
        assertTrue(content.contains("claims:"), content);
        assertTrue(content.contains("scope: shop"), content);
        assertTrue(content.contains("key: order-1"), content);
        assertTrue(content.contains("state: CLAIMED"), content);
        assertTrue(content.contains("claimed-at:"), content);
        assertTrue(content.contains("expires-at:"), content);

        // 新实例从同一文件重载：状态、时间戳原样恢复
        FileIdempotencyService reloaded = new FileIdempotencyService(file, logger);
        assertEquals(1, reloaded.size());
        assertEquals(Optional.of(claim), reloaded.find("shop", "order-1"));
        assertFalse(reloaded.claim("shop", "order-1", 60_000L));
        assertTrue(logs.isEmpty(), "正常路径不应有告警");
    }

    @Test
    void markDoneBlocksFutureClaimsAndSurvivesReload() throws IOException {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);
        assertTrue(service.claim("shop", "order-1", 60_000L));
        Claim before = service.find("shop", "order-1").orElseThrow();

        service.markDone("shop", "order-1");

        Claim done = service.find("shop", "order-1").orElseThrow();
        assertEquals(ClaimState.DONE, done.state());
        assertEquals(before.claimedAt(), done.claimedAt(), "完成时保留原领取时间");
        assertEquals(0L, done.expiresAt());
        assertFalse(done.expired(Long.MAX_VALUE), "DONE 标记自身不按时间过期");
        assertFalse(service.claim("shop", "order-1", 60_000L));

        // 对未知键 markDone 会直接写入一条 DONE
        service.markDone("shop", "manual-done");
        Claim manual = service.find("shop", "manual-done").orElseThrow();
        assertEquals(ClaimState.DONE, manual.state());
        assertEquals(0L, manual.expiresAt());
        assertTrue(manual.claimedAt() > 0);
        assertEquals(2, service.size());

        FileIdempotencyService reloaded = new FileIdempotencyService(file, logger);
        assertEquals(2, reloaded.size());
        assertFalse(reloaded.claim("shop", "order-1", 1_000L), "重启后 DONE 仍阻止重复处理");
        assertEquals(ClaimState.DONE, reloaded.find("shop", "manual-done").orElseThrow().state());
        assertTrue(Files.readString(file).contains("state: DONE"));
    }

    @Test
    void releaseRemovesClaimAndAllowsReclaim() {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);
        assertTrue(service.claim("shop", "k", 60_000L));
        service.release("shop", "k");

        assertTrue(service.find("shop", "k").isEmpty());
        assertEquals(0, service.size());
        assertFalse(read(file).contains("key: k"));

        assertTrue(service.claim("shop", "k", 60_000L), "释放后可以重新认领");
        service.release("shop", "never-claimed");
        assertEquals(1, service.size());
        assertEquals(1, new FileIdempotencyService(file, logger).size());
    }

    @Test
    void blankScopeOrKeyIsRejectedBeforeTouchingDisk() {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);

        assertThrows(IllegalArgumentException.class, () -> service.claim(null, "k", 1_000L));
        assertThrows(IllegalArgumentException.class, () -> service.claim("   ", "k", 1_000L));
        assertThrows(IllegalArgumentException.class, () -> service.claim("s", null, 1_000L));
        assertThrows(IllegalArgumentException.class, () -> service.claim("s", "", 1_000L));
        assertThrows(IllegalArgumentException.class, () -> service.claim("s", "   ", 1_000L));
        assertThrows(IllegalArgumentException.class, () -> service.markDone("", "k"));
        assertThrows(IllegalArgumentException.class, () -> service.markDone("s", "  "));
        assertThrows(IllegalArgumentException.class, () -> service.release("s", "  "));
        assertThrows(IllegalArgumentException.class, () -> service.find(null, "k"));

        assertEquals(0, service.size());
        assertFalse(Files.exists(file), "非法参数不得写出数据文件");
    }

    @Test
    void scopeAndKeyAreTrimmedForIdentity() {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);

        assertTrue(service.claim(" shop ", " order-1 ", 60_000L));
        assertEquals(1, service.size());
        assertFalse(service.claim("shop", "order-1", 60_000L), "trim 后视为同一标记");
        assertTrue(service.find("shop", "order-1").isPresent());

        service.markDone("shop", "order-1");
        assertEquals(ClaimState.DONE, service.find("shop", "order-1").orElseThrow().state());

        service.release("shop", "order-1");
        assertEquals(0, service.size());
    }

    // ── 过期与重领 ────────────────────────────────────────────────────────────

    @Test
    void nonPositiveTtlMeansNoExpiry() {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);

        assertTrue(service.claim("shop", "forever", 0L));
        Claim claim = service.find("shop", "forever").orElseThrow();
        assertEquals(0L, claim.expiresAt());
        assertFalse(claim.expired(Long.MAX_VALUE));
        assertFalse(service.claim("shop", "forever", 60_000L), "无过期时间的 CLAIMED 必须等 release/markDone");

        assertTrue(service.claim("shop", "negative-ttl", -10L));
        assertEquals(0L, service.find("shop", "negative-ttl").orElseThrow().expiresAt());
    }

    @Test
    void expiredClaimIsCleanedByFindOrReclaimedDirectly() {
        FileIdempotencyService service = new FileIdempotencyService(file, logger);

        // find 遇到过期 CLAIMED：自动删除并返回空
        // TTL 用 500ms 而不是 5ms：claim 与紧接着的 find 之间若遇到 Gradle
        // 并行构建抢调度，5ms 足以让标记在 find 之前就过期，造成假红。
        assertTrue(service.claim("shop", "auto", 500L));
        Claim auto = service.find("shop", "auto").orElseThrow();
        awaitUntil(auto.expiresAt());
        assertTrue(service.find("shop", "auto").isEmpty());
        assertEquals(0, service.size());

        // 不先 find 直接 claim：过期标记可被重新认领并刷新时间
        assertTrue(service.claim("shop", "direct", 500L));
        Claim old = service.find("shop", "direct").orElseThrow();
        awaitUntil(old.expiresAt());
        assertTrue(service.claim("shop", "direct", 60_000L));
        Claim renewed = service.find("shop", "direct").orElseThrow();
        assertEquals(ClaimState.CLAIMED, renewed.state());
        assertTrue(renewed.expiresAt() > old.expiresAt());
        assertFalse(service.claim("shop", "direct", 60_000L), "新认领未过期前不可再次认领");

        FileIdempotencyService reloaded = new FileIdempotencyService(file, logger);
        assertEquals(1, reloaded.size());
        assertEquals(renewed, reloaded.find("shop", "direct").orElseThrow());
    }

    // ── purge ─────────────────────────────────────────────────────────────────

    @Test
    void purgeCleansExpiredClaimsAndDoneByScopeAndRetention() throws IOException {
        long now = System.currentTimeMillis();
        Files.createDirectories(file.getParent());
        Files.writeString(file, ""
                + "claims:\n"
                + "- scope: shop\n  key: done-old\n  state: DONE\n  claimed-at: 1000\n  expires-at: 0\n"
                + "- scope: shop\n  key: done-new\n  state: DONE\n  claimed-at: " + now + "\n  expires-at: 0\n"
                + "- scope: shop\n  key: claimed-expired\n  state: CLAIMED\n  claimed-at: 1000\n  expires-at: 1000\n"
                + "- scope: shop\n  key: claimed-active\n  state: CLAIMED\n  claimed-at: 1000\n  expires-at: " + (now + 60_000L) + "\n"
                + "- scope: other\n  key: done-old\n  state: DONE\n  claimed-at: 1000\n  expires-at: 0\n");
        FileIdempotencyService service = new FileIdempotencyService(file, logger);
        assertEquals(5, service.size());
        assertTrue(logs.isEmpty(), "合法的 YAML 加载不应有告警");

        Claim active = service.find("shop", "claimed-active").orElseThrow();
        assertEquals(ClaimState.CLAIMED, active.state());
        assertEquals(1000L, active.claimedAt());
        assertEquals(now + 60_000L, active.expiresAt());
        assertEquals(now, service.find("shop", "done-new").orElseThrow().claimedAt());

        // 只清 shop：过期的 CLAIMED + 超期的 DONE
        assertEquals(2, service.purge("shop", 60_000L));
        assertEquals(3, service.size());
        assertTrue(service.find("shop", "done-old").isEmpty());
        assertTrue(service.find("shop", "claimed-expired").isEmpty());
        assertTrue(service.find("shop", "done-new").isPresent());
        assertTrue(service.find("shop", "claimed-active").isPresent());
        assertTrue(service.find("other", "done-old").isPresent(), "不同 scope 不受影响");

        // doneRetention <= 0 立即清 DONE；空 scope 表示所有 scope
        assertEquals(2, service.purge("", 0L));
        assertEquals(1, service.size());
        assertTrue(service.find("shop", "claimed-active").isPresent());

        assertEquals(0, service.purge("shop", 60_000L));
        assertEquals(0, service.purge(null, 0L));
        assertEquals(1, service.size());

        // purge 结果已写盘
        FileIdempotencyService reloaded = new FileIdempotencyService(file, logger);
        assertEquals(1, reloaded.size());
        assertTrue(reloaded.find("shop", "claimed-active").isPresent());
    }

    // ── 落盘失败降级 ──────────────────────────────────────────────────────────

    @Test
    void saveFailureIsLoggedInsteadOfThrown() throws IOException {
        Path directoryAsFile = dir.resolve("idempotency-as-dir");
        Files.createDirectories(directoryAsFile);
        FileIdempotencyService service = new FileIdempotencyService(directoryAsFile, logger);

        assertTrue(service.claim("shop", "k", 60_000L), "落盘失败时仍保留内存状态");
        assertEquals(1, service.size());
        assertTrue(logs.stream().anyMatch(record -> record.getLevel() == Level.WARNING
                        && record.getMessage() != null
                        && record.getMessage().contains("cannot save idempotency file")),
                "落盘失败必须留下 WARNING 日志");
    }
}
