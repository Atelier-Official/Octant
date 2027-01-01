package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.craft.CraftQuote;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * 默认背包 journal 的持久化快照目录。
 *
 * <p>只在 {@code begin()} 成功、材料真正被扣除之后写入一份 {@code <quote>.yml}；
 * {@code commit()}/{@code rollback()} 完成后删除。服务重启时扫描残留文件：玩家在线则
 * 恢复背包与经验，离线则改名为 {@code .orphan} 保留排查，绝不擅自改动离线玩家数据。</p>
 *
 * <p>文件只保存默认 journal 能还原的字段（背包槽位、经验总量/等级/进度），不保存
 * 配方与报价；恢复的目的只是把玩家退回事务前状态，而不是重放炼制。</p>
 */
final class CraftJournalStore {

    private static final String SUFFIX = ".yml";
    private static final String ORPHAN_SUFFIX = ".orphan";

    private final Path directory;
    private final Logger logger;

    CraftJournalStore(Path directory, Logger logger) {
        this.directory = directory;
        this.logger = logger;
    }

    /** 写盘失败只告警，不阻断会话：内存 journal 仍然有效。 */
    boolean write(UUID quoteId, CraftQuote quote, JournalSnapshot snapshot) {
        try {
            Files.createDirectories(directory);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("quote", quoteId.toString());
            yaml.set("player", snapshot.playerId().toString());
            yaml.set("recipe", quote.recipe().id());
            yaml.set("station", quote.recipe().station());
            yaml.set("created-at", System.currentTimeMillis());
            yaml.set("inventory-size", snapshot.inventory().length);
            yaml.set("experience.total", snapshot.totalExperience());
            yaml.set("experience.level", snapshot.level());
            yaml.set("experience.progress", (double) snapshot.exp());
            List<Map<String, Object>> items = new ArrayList<>();
            for (int slot = 0; slot < snapshot.inventory().length; slot++) {
                ItemStack stack = snapshot.inventory()[slot];
                if (stack == null) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("slot", slot);
                entry.put("item", stack.serialize());
                items.add(entry);
            }
            yaml.set("items", items);
            yaml.save(fileFor(quoteId).toFile());
            return true;
        } catch (IOException | RuntimeException error) {
            logger.log(Level.WARNING, "Craft journal snapshot write failed for quote " + quoteId,
                    error);
            return false;
        }
    }

    Optional<JournalSnapshot> read(UUID quoteId) {
        Path file = fileFor(quoteId);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
            UUID playerId = UUID.fromString(required(yaml.getString("player"), "player"));
            int size = Math.max(yaml.getInt("inventory-size", 0), 0);
            ItemStack[] inventory = new ItemStack[size];
            List<Map<String, Object>> entries = mapList(yaml.get("items"));
            for (Map<String, Object> entry : entries) {
                Object slotValue = entry.get("slot");
                if (!(slotValue instanceof Number number)) {
                    continue;
                }
                int slot = number.intValue();
                Map<String, Object> item = asMap(entry.get("item"));
                if (slot < 0 || item == null) {
                    continue;
                }
                if (slot >= inventory.length) {
                    ItemStack[] grown = new ItemStack[slot + 1];
                    System.arraycopy(inventory, 0, grown, 0, inventory.length);
                    inventory = grown;
                }
                inventory[slot] = ItemStack.deserialize(item);
            }
            return Optional.of(new JournalSnapshot(playerId, inventory,
                    yaml.getInt("experience.total", 0),
                    yaml.getInt("experience.level", 0),
                    (float) yaml.getDouble("experience.progress", 0.0D)));
        } catch (RuntimeException error) {
            logger.log(Level.WARNING, "Craft journal snapshot read failed: " + file, error);
            return Optional.empty();
        }
    }

    void delete(UUID quoteId) {
        try {
            Files.deleteIfExists(fileFor(quoteId));
        } catch (IOException error) {
            logger.log(Level.WARNING, "Craft journal snapshot delete failed for quote " + quoteId,
                    error);
        }
    }

    /**
     * 服务启动时处理残留快照。返回统计供模块日志展示；失败文件改名后不再参与下轮扫描。
     */
    RecoverReport recover() {
        int recovered = 0;
        int orphaned = 0;
        int failed = 0;
        try {
            Files.createDirectories(directory);
        } catch (IOException error) {
            logger.log(Level.WARNING, "Cannot create craft journal directory " + directory, error);
            return new RecoverReport(0, 0, 0, 0);
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(directory)) {
            files = stream.filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                    .sorted()
                    .toList();
        } catch (IOException error) {
            logger.log(Level.WARNING, "Cannot list craft journal directory " + directory, error);
            return new RecoverReport(0, 0, 0, 0);
        }
        for (Path file : files) {
            UUID quoteId = quoteIdOf(file);
            if (quoteId == null) {
                failed++;
                markOrphan(file);
                continue;
            }
            Optional<JournalSnapshot> snapshot = read(quoteId);
            if (snapshot.isEmpty()) {
                failed++;
                markOrphan(file);
                continue;
            }
            Player player = Bukkit.getPlayer(snapshot.get().playerId());
            if (player == null) {
                // 服务重启时玩家尚未登录，快照必须保留到 PlayerJoinEvent 再恢复。
                // 旧实现直接改名 .orphan，会让 recovered 路径在重启场景永远不可达。
                continue;
            }
            if (!restore(player, snapshot.get())) {
                orphaned++;
                markOrphan(file);
                continue;
            }
            delete(quoteId);
            recovered++;
            logger.info("Craft journal restored for " + player.getName() + " (" + quoteId + ")");
        }
        return new RecoverReport(recovered, orphaned, failed, pendingCount());
    }

    /**
     * 玩家登录后恢复属于自己的残留快照。
     *
     * <p>服务启动时玩家不可能在线，离线快照会被保留；只有登录事件才真正执行
     * 背包/经验回滚。返回恢复条数，供登录日志与探针断言。</p>
     */
    int recoverFor(Player player) {
        if (player == null) {
            return 0;
        }
        int recovered = 0;
        for (Path file : listSnapshots()) {
            UUID quoteId = quoteIdOf(file);
            if (quoteId == null) {
                markOrphan(file);
                continue;
            }
            Optional<JournalSnapshot> snapshot = read(quoteId);
            if (snapshot.isEmpty()) {
                markOrphan(file);
                continue;
            }
            if (!snapshot.get().playerId().equals(player.getUniqueId())) {
                continue;
            }
            if (!restore(player, snapshot.get())) {
                markOrphan(file);
                continue;
            }
            delete(quoteId);
            recovered++;
            logger.info("Craft journal restored on join for " + player.getName()
                    + " (" + quoteId + ")");
        }
        return recovered;
    }

    private List<Path> listSnapshots() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                    .sorted()
                    .toList();
        } catch (IOException error) {
            logger.log(Level.WARNING, "Cannot list craft journal directory " + directory, error);
            return List.of();
        }
    }

    int pendingCount() {
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return (int) stream.filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                    .count();
        } catch (IOException error) {
            logger.log(Level.WARNING, "Cannot count craft journal directory " + directory, error);
            return -1;
        }
    }

    private boolean restore(Player player, JournalSnapshot snapshot) {
        try {
            ItemStack[] current = player.getInventory().getContents();
            if (current.length != snapshot.inventory().length) {
                logger.warning("Craft journal size mismatch for " + player.getUniqueId()
                        + ": snapshot=" + snapshot.inventory().length
                        + ", current=" + current.length);
                return false;
            }
            player.getInventory().setContents(cloneStacks(snapshot.inventory()));
            player.setTotalExperience(snapshot.totalExperience());
            player.setLevel(snapshot.level());
            player.setExp(snapshot.exp());
            return true;
        } catch (RuntimeException error) {
            logger.log(Level.WARNING, "Craft journal restore failed for " + player.getUniqueId(),
                    error);
            return false;
        }
    }

    private void markOrphan(Path file) {
        try {
            Files.move(file, file.resolveSibling(file.getFileName() + ORPHAN_SUFFIX),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            logger.log(Level.WARNING, "Cannot mark craft journal orphan: " + file, error);
        }
    }

    private Path fileFor(UUID quoteId) {
        return directory.resolve(quoteId + SUFFIX);
    }

    private static UUID quoteIdOf(Path file) {
        String name = file.getFileName().toString();
        if (!name.endsWith(SUFFIX)) {
            return null;
        }
        try {
            return UUID.fromString(name.substring(0, name.length() - SUFFIX.length()));
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("craft journal field missing: " + field);
        }
        return value;
    }

    private static ItemStack[] cloneStacks(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int index = 0; index < source.length; index++) {
            copy[index] = source[index] == null ? null : source[index].clone();
        }
        return copy;
    }

    private static List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            Map<String, Object> map = asMap(item);
            if (map != null) {
                result.add(map);
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        Object plain = plain(value);
        return plain instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    /** YAML 读取列表项会得到 MemorySection，这里统一递归转成纯 Map/List。 */
    private static Object plain(Object value) {
        if (value instanceof ConfigurationSection section) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (String key : section.getKeys(false)) {
                map.put(key, plain(section.get(key)));
            }
            return map;
        }
        if (value instanceof Map<?, ?> raw) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                map.put(String.valueOf(entry.getKey()), plain(entry.getValue()));
            }
            return map;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(plain(item));
            }
            return result;
        }
        return value;
    }

    record RecoverReport(int recovered, int orphaned, int failed, int pending) {

        String summary() {
            return "recovered=" + recovered + ", orphaned=" + orphaned
                    + ", failed=" + failed + ", pending=" + pending;
        }
    }
}
