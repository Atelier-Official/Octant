package cc.wecraft.octant.internal.tx;

import cc.wecraft.octant.api.item.ItemRef;
import cc.wecraft.octant.api.tx.LedgerRequest;
import cc.wecraft.octant.api.tx.LedgerSnapshot;
import cc.wecraft.octant.api.tx.LedgerState;
import cc.wecraft.octant.api.tx.ResourceLine;
import cc.wecraft.octant.api.tx.SettlementPlan;
import org.bukkit.configuration.file.YamlConfiguration;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;
import java.util.stream.Stream;

/** 账本快照目录：冻结状态、原始资源行与结算计划落盘，供查询与崩溃恢复。 */
public final class LedgerStore implements AutoCloseable {

    private static final String SUFFIX = ".yml";
    private static final String ORPHAN_SUFFIX = ".orphan";
    private static final long FLUSH_TIMEOUT_SECONDS = 30L;

    private final Path directory;
    private final Logger logger;
    private final boolean asynchronous;
    private final ExecutorService writer;
    private volatile Thread writerThread;

    public LedgerStore(Path directory, Logger logger) {
        this(directory, logger, false);
    }

    /**
     * @param asynchronous true 时所有写操作进入单线程队列，读操作先 flush 再读；
     *                     false 时保持调用线程同步落盘。
     */
    public LedgerStore(Path directory, Logger logger, boolean asynchronous) {
        this.directory = directory;
        this.logger = logger;
        this.asynchronous = asynchronous;
        this.writer = asynchronous ? Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "Octant-Tx-Journal");
            thread.setDaemon(true);
            writerThread = thread;
            return thread;
        }) : null;
    }

    public boolean asynchronous() {
        return asynchronous;
    }

    public void write(UUID handleId, LedgerRequest request, ItemStack[] inventory,
                      int totalExperience, int level, float exp, List<ResourceLine> coins) {
        submit(() -> writeNow(handleId, request, inventory, totalExperience, level, exp, coins));
    }

    private void writeNow(UUID handleId, LedgerRequest request, ItemStack[] inventory,
                          int totalExperience, int level, float exp, List<ResourceLine> coins) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("handle", handleId.toString());
        yaml.set("player", request.holder().toString());
        yaml.set("business-key", request.businessKey());
        yaml.set("state", LedgerState.OPEN.name());
        yaml.set("created-at", System.currentTimeMillis());
        yaml.set("updated-at", System.currentTimeMillis());
        yaml.set("resources", encodeResources(request.resources()));
        yaml.set("release-progress", new ArrayList<>());
        applyInventory(yaml, inventory, totalExperience, level, exp, coins);
        save(handleId, yaml);
    }

    public void updateState(UUID handleId, LedgerState state, SettlementPlan plan) {
        submit(() -> updateStateNow(handleId, state, plan));
    }

    private void updateStateNow(UUID handleId, LedgerState state, SettlementPlan plan) {
        try {
            Path path = file(handleId);
            if (!Files.exists(path)) {
                return;
            }
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(path.toFile());
            yaml.set("state", state.name());
            yaml.set("updated-at", System.currentTimeMillis());
            if (plan != null) {
                yaml.set("plan", new ArrayList<>(plan.keepRatios()));
            }
            yaml.save(path.toFile());
        } catch (IOException | RuntimeException error) {
            logger.warning("tx: cannot update ledger " + handleId + ": " + error.getMessage());
        }
    }

    public List<Snapshot> pending(UUID holder) {
        flush();
        return listNow().stream().filter(snapshot -> snapshot.holder().equals(holder)).toList();
    }

    public Optional<Snapshot> findByBusinessKey(UUID holder, String businessKey) {
        if (businessKey == null || businessKey.isBlank()) {
            return Optional.empty();
        }
        flush();
        return listNow().stream()
                .filter(snapshot -> snapshot.holder().equals(holder))
                .filter(snapshot -> businessKey.equals(snapshot.businessKey()))
                .findFirst();
    }

    public Optional<Snapshot> read(UUID handleId) {
        flush();
        Path path = file(handleId);
        return Files.exists(path) ? read(path) : Optional.empty();
    }

    /** 已完成的释放行下标；用于 commit 部分失败后的续跑。 */
    public List<Integer> releaseProgress(UUID handleId) {
        return read(handleId).map(Snapshot::releasedIndexes).orElse(List.of());
    }

    /** 标记一行已释放；必须在资源实际发出后调用，失败时保留此前进度。 */
    public void markReleased(UUID handleId, int index) {
        submit(() -> markReleasedNow(handleId, index));
    }

    private void markReleasedNow(UUID handleId, int index) {
        try {
            Path path = file(handleId);
            if (!Files.exists(path)) {
                return;
            }
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(path.toFile());
            List<Integer> progress = new ArrayList<>(yaml.getIntegerList("release-progress"));
            if (!progress.contains(index)) {
                progress.add(index);
            }
            yaml.set("release-progress", progress);
            yaml.set("updated-at", System.currentTimeMillis());
            yaml.save(path.toFile());
        } catch (IOException | RuntimeException error) {
            logger.warning("tx: cannot mark release progress " + index + " for " + handleId
                    + ": " + error.getMessage());
        }
    }

    public int size() {
        flush();
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(directory)) {
            return (int) files.filter(path -> path.getFileName().toString().endsWith(SUFFIX)).count();
        } catch (IOException error) {
            return 0;
        }
    }

    public void delete(UUID handleId) {
        submit(() -> deleteNow(handleId));
    }

    private void deleteNow(UUID handleId) {
        try {
            Files.deleteIfExists(file(handleId));
        } catch (IOException error) {
            logger.warning("tx: cannot delete ledger " + handleId + ": " + error.getMessage());
        }
    }

    /**
     * 等待此前提交的写任务全部完成。异步模式下查询与关服前必须调用；同步模式为空操作。
     */
    public void flush() {
        if (writer == null || Thread.currentThread() == writerThread) {
            return;
        }
        try {
            writer.submit(() -> {
            }).get(FLUSH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (RejectedExecutionException error) {
            logger.warning("tx: journal writer is already closed");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            logger.warning("tx: interrupted while flushing journal");
        } catch (ExecutionException | TimeoutException error) {
            logger.warning("tx: journal flush failed: " + error.getMessage());
        }
    }

    @Override
    public void close() {
        if (writer == null) {
            return;
        }
        flush();
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) {
                writer.shutdownNow();
                logger.warning("tx: journal writer did not stop within 10s");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            writer.shutdownNow();
        }
    }

    private void submit(Runnable action) {
        if (writer == null) {
            execute(action);
            return;
        }
        try {
            writer.execute(() -> execute(action));
        } catch (RejectedExecutionException error) {
            logger.warning("tx: journal writer is already closed; write skipped");
        }
    }

    private void execute(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            logger.warning("tx: journal task failed: " + error.getMessage());
        }
    }

    private List<Snapshot> listNow() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Snapshot> result = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            files.filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                    .forEach(path -> read(path).ifPresent(result::add));
        } catch (IOException error) {
            logger.warning("tx: cannot list ledger directory: " + error.getMessage());
        }
        return result;
    }

    private void save(UUID handleId, YamlConfiguration yaml) {
        try {
            Files.createDirectories(directory);
            yaml.save(file(handleId).toFile());
        } catch (IOException | RuntimeException error) {
            logger.warning("tx: cannot persist ledger " + handleId + ": " + error.getMessage());
        }
    }

    private static void applyInventory(YamlConfiguration yaml, ItemStack[] inventory,
                                       int totalExperience, int level, float exp,
                                       List<ResourceLine> coins) {
        yaml.set("inventory-size", inventory.length);
        yaml.set("experience.total", totalExperience);
        yaml.set("experience.level", level);
        yaml.set("experience.progress", (double) exp);
        List<Map<String, Object>> items = new ArrayList<>();
        for (int slot = 0; slot < inventory.length; slot++) {
            ItemStack stack = inventory[slot];
            if (stack == null) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("slot", slot);
            entry.put("item", stack.serialize());
            items.add(entry);
        }
        yaml.set("items", items);
        List<Map<String, Object>> coinLines = new ArrayList<>();
        for (ResourceLine line : coins) {
            if (line.isItem()) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("currency", line.currency());
            entry.put("amount", line.coins());
            coinLines.add(entry);
        }
        yaml.set("coins", coinLines);
    }

    private static List<Map<String, Object>> encodeResources(List<ResourceLine> resources) {
        List<Map<String, Object>> encoded = new ArrayList<>();
        for (ResourceLine line : resources) {
            Map<String, Object> entry = new LinkedHashMap<>();
            if (line.isItem()) {
                entry.put("kind", "item");
                entry.put("item-key", line.item().key());
                entry.put("amount", line.item().amount());
            } else {
                entry.put("kind", "coins");
                entry.put("currency", line.currency());
                entry.put("amount", line.coins());
            }
            encoded.add(entry);
        }
        return encoded;
    }

    private Optional<Snapshot> read(Path path) {
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(path.toFile());
            UUID handleId = UUID.fromString(require(yaml, "handle"));
            UUID holder = UUID.fromString(require(yaml, "player"));
            String businessKey = yaml.getString("business-key", "");
            LedgerState state = LedgerState.valueOf(yaml.getString("state", LedgerState.OPEN.name()));
            List<ResourceLine> resources = decodeResources(yaml.getMapList("resources"));
            List<Double> ratios = yaml.getDoubleList("plan");
            SettlementPlan plan = ratios.isEmpty() ? null : new SettlementPlan(ratios);
            int size = yaml.getInt("inventory-size", 0);
            ItemStack[] inventory = new ItemStack[Math.max(0, size)];
            for (Map<?, ?> entry : yaml.getMapList("items")) {
                Object slotValue = entry.get("slot");
                Object itemValue = entry.get("item");
                if (!(slotValue instanceof Number slotNumber) || !(itemValue instanceof Map<?, ?> itemMap)) {
                    continue;
                }
                int slot = slotNumber.intValue();
                if (slot >= 0 && slot < inventory.length) {
                    inventory[slot] = ItemStack.deserialize(castMap(itemMap));
                }
            }
            List<ResourceLine> coins = new ArrayList<>();
            for (Map<?, ?> entry : yaml.getMapList("coins")) {
                Object currency = entry.get("currency");
                Object amount = entry.get("amount");
                if (currency instanceof String text && amount instanceof Number number) {
                    coins.add(ResourceLine.coins(number.doubleValue(), text));
                }
            }
            List<Integer> releasedIndexes = yaml.getIntegerList("release-progress");
            return Optional.of(new Snapshot(handleId, holder, businessKey, state, resources, plan,
                    yaml.getLong("created-at", 0), yaml.getLong("updated-at", 0),
                    inventory, yaml.getInt("experience.total", 0),
                    yaml.getInt("experience.level", 0),
                    (float) yaml.getDouble("experience.progress", 0.0), coins,
                    releasedIndexes));
        } catch (RuntimeException error) {
            logger.warning("tx: cannot read ledger " + path.getFileName() + ": " + error.getMessage());
            orphan(path);
            return Optional.empty();
        }
    }

    private static List<ResourceLine> decodeResources(List<Map<?, ?>> entries) {
        List<ResourceLine> resources = new ArrayList<>();
        for (Map<?, ?> entry : entries) {
            Object kind = entry.get("kind");
            Object amount = entry.get("amount");
            if (!(amount instanceof Number number)) {
                continue;
            }
            if ("item".equals(kind) && entry.get("item-key") instanceof String key) {
                resources.add(ResourceLine.item(ItemRef.parse(key, Math.max(1, number.intValue()))));
            } else if ("coins".equals(kind) && entry.get("currency") instanceof String currency) {
                resources.add(ResourceLine.coins(number.doubleValue(), currency));
            }
        }
        return resources;
    }

    private static Map<String, Object> castMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() instanceof String key) {
                result.put(key, entry.getValue());
            }
        }
        return result;
    }

    private static String require(org.bukkit.configuration.ConfigurationSection section, String key) {
        String value = section.getString(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("missing " + key);
        }
        return value;
    }

    private void orphan(Path path) {
        try {
            Files.move(path, path.resolveSibling(path.getFileName() + ORPHAN_SUFFIX),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            logger.warning("tx: cannot rename broken ledger: " + error.getMessage());
        }
    }

    private Path file(UUID handleId) {
        return directory.resolve(handleId + SUFFIX);
    }

    public record Snapshot(UUID handleId, UUID holder, String businessKey, LedgerState state,
                           List<ResourceLine> resources, SettlementPlan plan,
                           long createdAt, long updatedAt,
                           ItemStack[] inventory, int totalExperience, int level, float exp,
                           List<ResourceLine> coins, List<Integer> releasedIndexes) {

        public LedgerSnapshot ledger() {
            return new LedgerSnapshot(handleId, holder, businessKey, state, resources, plan,
                    createdAt, updatedAt);
        }
    }
}
