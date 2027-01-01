package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.tx.Claim;
import cc.wecraft.octant.api.tx.ClaimState;
import cc.wecraft.octant.api.tx.IdempotencyService;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

/** 文件持久化的幂等标记；启动加载、每次变更写盘，跨重启保持 claim 状态。 */
public final class FileIdempotencyService implements IdempotencyService {

    private static final char SEPARATOR = '\u0001';

    private final Path file;
    private final Logger logger;
    private final Map<String, Claim> claims = new LinkedHashMap<>();

    public FileIdempotencyService(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
        load();
    }

    @Override
    public synchronized boolean claim(String scope, String key, long ttlMillis) {
        String id = id(scope, key);
        long now = System.currentTimeMillis();
        Claim existing = claims.get(id);
        if (existing != null) {
            if (existing.state() == ClaimState.DONE) {
                return false;
            }
            if (!existing.expired(now)) {
                return false;
            }
        }
        long expiresAt = ttlMillis > 0 ? now + ttlMillis : 0;
        claims.put(id, new Claim(scope, key, ClaimState.CLAIMED, now, expiresAt));
        save();
        return true;
    }

    @Override
    public synchronized void markDone(String scope, String key) {
        String id = id(scope, key);
        long now = System.currentTimeMillis();
        Claim existing = claims.get(id);
        long claimedAt = existing == null ? now : existing.claimedAt();
        claims.put(id, new Claim(scope, key, ClaimState.DONE, claimedAt, 0));
        save();
    }

    @Override
    public synchronized void release(String scope, String key) {
        if (claims.remove(id(scope, key)) != null) {
            save();
        }
    }

    @Override
    public synchronized Optional<Claim> find(String scope, String key) {
        Claim claim = claims.get(id(scope, key));
        if (claim == null) {
            return Optional.empty();
        }
        if (claim.expired(System.currentTimeMillis())) {
            claims.remove(id(scope, key));
            save();
            return Optional.empty();
        }
        return Optional.of(claim);
    }

    @Override
    public synchronized int size() {
        return claims.size();
    }

    @Override
    public synchronized int purge(String scope, long doneRetentionMillis) {
        long now = System.currentTimeMillis();
        String cleanScope = scope == null ? "" : scope.trim();
        int before = claims.size();
        claims.entrySet().removeIf(entry -> {
            Claim claim = entry.getValue();
            if (!cleanScope.isEmpty() && !cleanScope.equals(claim.scope())) {
                return false;
            }
            if (claim.expired(now)) {
                return true;
            }
            if (claim.state() == ClaimState.DONE) {
                return doneRetentionMillis <= 0
                        || claim.claimedAt() <= now - doneRetentionMillis;
            }
            return false;
        });
        int removed = before - claims.size();
        if (removed > 0) {
            save();
        }
        return removed;
    }

    private static String id(String scope, String key) {
        String cleanScope = scope == null ? "" : scope.trim();
        String cleanKey = key == null ? "" : key.trim();
        if (cleanScope.isEmpty() || cleanKey.isEmpty()) {
            throw new IllegalArgumentException("scope and key must not be blank");
        }
        return cleanScope + SEPARATOR + cleanKey;
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
            for (Map<?, ?> entry : yaml.getMapList("claims")) {
                Object scope = entry.get("scope");
                Object key = entry.get("key");
                if (!(scope instanceof String scopeText) || !(key instanceof String keyText)) {
                    continue;
                }
                ClaimState state;
                try {
                    state = ClaimState.valueOf(String.valueOf(entry.get("state")));
                } catch (IllegalArgumentException error) {
                    state = ClaimState.CLAIMED;
                }
                long claimedAt = number(entry.get("claimed-at"));
                long expiresAt = number(entry.get("expires-at"));
                claims.put(id(scopeText, keyText),
                        new Claim(scopeText, keyText, state, claimedAt, expiresAt));
            }
        } catch (RuntimeException error) {
            logger.warning("tx: cannot load idempotency file " + file + ": " + error.getMessage());
        }
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            List<Map<String, Object>> entries = new ArrayList<>();
            for (Claim claim : claims.values()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("scope", claim.scope());
                entry.put("key", claim.key());
                entry.put("state", claim.state().name());
                entry.put("claimed-at", claim.claimedAt());
                entry.put("expires-at", claim.expiresAt());
                entries.add(entry);
            }
            yaml.set("claims", entries);
            yaml.save(file.toFile());
        } catch (IOException | RuntimeException error) {
            logger.warning("tx: cannot save idempotency file " + file + ": " + error.getMessage());
        }
    }
}
