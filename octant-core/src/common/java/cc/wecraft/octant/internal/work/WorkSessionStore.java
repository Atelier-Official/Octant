package cc.wecraft.octant.internal.work;

import cc.wecraft.octant.api.work.WorkSpec;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 读条会话的 YAML 存储。
 *
 * <p>只保存“仍在运行”的会话：已终结的会话在内存中移除后立即从文件消失，
 * 避免重启后把已完成/已取消的会话重新加载。写入采用临时文件 + 原子替换，
 * 崩溃时最多丢失一个保存周期内的进度，不会读到半份 YAML。</p>
 */
public final class WorkSessionStore {

    private final Path file;

    public WorkSessionStore(JavaPlugin plugin, String relativePath) {
        this.file = plugin.getDataFolder().toPath().resolve(relativePath);
    }

    List<StoredSession> load() {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection root = yaml.getConfigurationSection("sessions");
        if (root == null) {
            return List.of();
        }
        List<StoredSession> sessions = new ArrayList<>();
        for (String rawId : root.getKeys(false)) {
            ConfigurationSection section = root.getConfigurationSection(rawId);
            if (section == null) {
                continue;
            }
            try {
                UUID id = UUID.fromString(rawId);
                UUID holder = UUID.fromString(section.getString("holder", ""));
                String businessKey = section.getString("business-key", "");
                String serialKey = section.getString("serial-key", "");
                int duration = section.getInt("duration-ticks", 0);
                int elapsed = section.getInt("elapsed-ticks", 0);
                long startedAt = section.getLong("started-at", System.currentTimeMillis());
                if (duration < 1) {
                    continue;
                }
                Map<String, String> payload = new LinkedHashMap<>();
                ConfigurationSection payloadSection = section.getConfigurationSection("payload");
                if (payloadSection != null) {
                    for (String key : payloadSection.getKeys(false)) {
                        payload.put(key, payloadSection.getString(key, ""));
                    }
                }
                WorkSpec spec = new WorkSpec(holder, businessKey, serialKey, duration, payload);
                sessions.add(new StoredSession(id, spec,
                        Math.max(0, Math.min(duration - 1, elapsed)), startedAt));
            } catch (RuntimeException ignored) {
                // 单条记录损坏时跳过；其余会话仍可恢复，日志由调用方汇总。
            }
        }
        return sessions;
    }

    void save(Collection<StoredSession> sessions) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", 1);
        ConfigurationSection root = yaml.createSection("sessions");
        for (StoredSession session : sessions) {
            ConfigurationSection section = root.createSection(session.id().toString());
            section.set("holder", session.spec().holder().toString());
            section.set("business-key", session.spec().businessKey());
            section.set("serial-key", session.spec().serialKey());
            section.set("duration-ticks", session.spec().durationTicks());
            section.set("elapsed-ticks", session.elapsedTicks());
            section.set("started-at", session.startedAtMillis());
            if (!session.spec().payload().isEmpty()) {
                section.set("payload", session.spec().payload());
            }
        }
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            throw new IllegalStateException("cannot save work sessions to " + file, error);
        }
    }

    void clear() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException error) {
            throw new IllegalStateException("cannot clear work sessions at " + file, error);
        }
    }

    /** 存储层的最小记录；不引用内部 Active，避免持久化与运行时状态耦合。 */
    record StoredSession(UUID id, WorkSpec spec, int elapsedTicks, long startedAtMillis) {
    }
}
