package cc.wecraft.octant.probe.persist;

import cc.wecraft.octant.api.Octant;
import cc.wecraft.octant.api.command.CommandRegistration;
import cc.wecraft.octant.api.command.CommandSpec;
import cc.wecraft.octant.api.command.SubcommandSpec;
import cc.wecraft.octant.api.data.Codec;
import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.data.DataStore;
import cc.wecraft.octant.api.data.Repository;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 持久化演练探针：向真实 Octant DataService 批量写入/回读确定 payload，
 * 所有结果同时打印到控制台回复与插件日志，供演练脚本采集和门禁校验。
 *
 * <p>只依赖 {@code octant-api}，不打包 API 类；仅用于本地/离线演练，
 * 不属于正式交付物，也不随 {@code dist/} 发布。</p>
 */
public final class PersistPlugin extends JavaPlugin {

    private static final int DEFAULT_COUNT = 2000;
    private static final int DEFAULT_PAYLOAD_BYTES = 512;
    private static final int MAX_COUNT = 50_000;
    private static final int MIN_PAYLOAD_BYTES = 64;
    private static final int MAX_PAYLOAD_BYTES = 4096;
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern TAG = Pattern.compile("[a-zA-Z0-9_-]{1,24}");

    private static final Codec<String> STRING_CODEC = new Codec<>() {
        @Override
        public String encode(String value) {
            return value;
        }

        @Override
        public String decode(String payload) {
            return payload;
        }
    };

    private CommandRegistration command;

    @Override
    public void onEnable() {
        CommandSpec spec = CommandSpec.builder("persist")
            .description("Octant 持久化演练探针（写入/回读确定数据并输出校验和）")
            .permission("octant.persist")
            .subcommand(
                SubcommandSpec.builder("seed")
                    .description("批量写入确定 payload 并 flush（seed <namespace> <tag> [count] [payloadBytes]）")
                    .usage("<namespace> <tag> [count] [payloadBytes]")
                    .handler(context -> {
                        String line;
                        try {
                            String namespace = requireNamespace(context.arg(0));
                            String tag = requireTag(context.arg(1));
                            int count = parseCount(context.arg(2), DEFAULT_COUNT);
                            int bytes = parsePayloadBytes(context.arg(3), DEFAULT_PAYLOAD_BYTES);
                            line = seed(namespace, tag, count, bytes);
                        } catch (RuntimeException error) {
                            line = "Persist seed: passed=false, error=" + clean(error);
                            this.getLogger().warning(line);
                        }
                        this.getLogger().info(line);
                        context.reply(line);
                    })
                    .build()
            )
            .subcommand(
                SubcommandSpec.builder("read")
                    .description("回读并校验 payload（read <namespace> <tag> <count> <payloadBytes> <checksum>）")
                    .usage("<namespace> <tag> <count> <payloadBytes> <checksum>")
                    .handler(context -> {
                        String line;
                        try {
                            String namespace = requireNamespace(context.arg(0));
                            String tag = requireTag(context.arg(1));
                            int count = parseCount(context.arg(2), -1);
                            int bytes = parsePayloadBytes(context.arg(3), -1);
                            String expected = requireChecksum(context.arg(4));
                            line = read(namespace, tag, count, bytes, expected);
                        } catch (RuntimeException error) {
                            line = "Persist read: passed=false, error=" + clean(error);
                            this.getLogger().warning(line);
                        }
                        this.getLogger().info(line);
                        context.reply(line);
                    })
                    .build()
            )
            .build();
        this.command = Octant.api().commands().register(spec, this.getName());
        this.getLogger().info("Persist probe ready: owner=" + this.command.owner());
    }

    @Override
    public void onDisable() {
        if (this.command != null) {
            this.command.unregister();
            this.command = null;
        }
    }

    private String seed(String namespace, String tag, int count, int bytes) {
        DataService data = dataService();
        DataStore store = data.store(DataDomain.of(namespace));
        Repository<String, String> records = store.repository("records", String.class, STRING_CODEC);
        long t0 = System.nanoTime();
        MessageDigest digest = newDigest();
        for (int i = 0; i < count; i++) {
            String value = payload(tag, i, bytes);
            records.save(id(i), value);
            digest.update(value.getBytes(StandardCharsets.UTF_8));
        }
        long t1 = System.nanoTime();
        store.flush();
        long t2 = System.nanoTime();
        double enqueueMs = ms(t1 - t0);
        double flushMs = ms(t2 - t1);
        double totalMs = ms(t2 - t0);
        double writesPerSec = totalMs <= 0 ? 0.0 : count / (totalMs / 1000.0);
        String checksum = hex(digest.digest());
        return String.format(Locale.ROOT,
            "Persist seed: passed=true, ns=%s, tag=%s, count=%d, payloadBytes=%d, enqueueMs=%.3f, flushMs=%.3f, totalMs=%.3f, writesPerSec=%.3f, checksum=%s",
            namespace, tag, count, bytes, enqueueMs, flushMs, totalMs, writesPerSec, checksum);
    }

    private String read(String namespace, String tag, int count, int bytes, String expectedChecksum) {
        DataService data = dataService();
        DataStore store = data.store(DataDomain.of(namespace));
        Repository<String, String> records = store.repository("records", String.class, STRING_CODEC);
        long[] samples = new long[count];
        int valid = 0;
        int invalid = 0;
        int missing = 0;
        MessageDigest digest = newDigest();
        long start = System.nanoTime();
        for (int i = 0; i < count; i++) {
            long opStart = System.nanoTime();
            Optional<String> value = records.find(id(i));
            long elapsed = System.nanoTime() - opStart;
            samples[i] = elapsed;
            String expected = payload(tag, i, bytes);
            if (value.isEmpty()) {
                missing++;
                invalid++;
            } else if (expected.equals(value.get())) {
                valid++;
                digest.update(value.get().getBytes(StandardCharsets.UTF_8));
            } else {
                invalid++;
            }
        }
        long total = System.nanoTime() - start;
        long[] sorted = Arrays.copyOf(samples, samples.length);
        Arrays.sort(sorted);
        long p50 = percentile(sorted, 0.50);
        long p95 = percentile(sorted, 0.95);
        long p99 = percentile(sorted, 0.99);
        long max = sorted[sorted.length - 1];
        String checksum = hex(digest.digest());
        boolean matched = valid == count && invalid == 0 && checksum.equals(expectedChecksum);
        double readMs = ms(total);
        return String.format(Locale.ROOT,
            "Persist read: passed=%s, ns=%s, tag=%s, count=%d, payloadBytes=%d, valid=%d, invalid=%d, missing=%d, matched=%s, readMs=%.3f, avgUs=%.3f, p50Us=%.3f, p95Us=%.3f, p99Us=%.3f, maxUs=%.3f, checksum=%s, expectedChecksum=%s",
            matched, namespace, tag, count, bytes, valid, invalid, missing, matched, readMs,
            total / (double) count / 1000.0, p50 / 1000.0, p95 / 1000.0, p99 / 1000.0, max / 1000.0,
            checksum, expectedChecksum);
    }

    private DataService dataService() {
        DataService data = Octant.api().services().find(DataService.class).orElse(null);
        if (data == null) {
            throw new IllegalStateException("data service unavailable (modules/data disabled?)");
        }
        return data;
    }

    private static String payload(String tag, int index, int bytes) {
        String prefix = tag + ":" + String.format(Locale.ROOT, "%06d", index) + ":";
        if (bytes < prefix.length()) {
            throw new IllegalArgumentException("payloadBytes too small: " + bytes);
        }
        StringBuilder builder = new StringBuilder(bytes);
        builder.append(prefix);
        String filler = "octant-persist-0123456789abcdef";
        while (builder.length() < bytes) {
            int need = bytes - builder.length();
            builder.append(filler, 0, Math.min(need, filler.length()));
        }
        return builder.toString();
    }

    private static String id(int index) {
        return String.format(Locale.ROOT, "%06d", index);
    }

    private static String requireNamespace(String value) {
        if (value == null || !NAMESPACE.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid namespace (expected [a-z0-9_-]{1,32})");
        }
        return value;
    }

    private static String requireTag(String value) {
        if (value == null || !TAG.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid tag (expected [a-zA-Z0-9_-]{1,24})");
        }
        return value;
    }

    private static int parseCount(String value, int fallback) {
        if (value == null) {
            if (fallback < 0) {
                throw new IllegalArgumentException("count is required");
            }
            return fallback;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("count must be an integer");
        }
        if (parsed < 1 || parsed > MAX_COUNT) {
            throw new IllegalArgumentException("count out of range 1.." + MAX_COUNT);
        }
        return parsed;
    }

    private static int parsePayloadBytes(String value, int fallback) {
        if (value == null) {
            if (fallback < 0) {
                throw new IllegalArgumentException("payloadBytes is required");
            }
            return fallback;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("payloadBytes must be an integer");
        }
        if (parsed < MIN_PAYLOAD_BYTES || parsed > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("payloadBytes out of range " + MIN_PAYLOAD_BYTES + ".." + MAX_PAYLOAD_BYTES);
        }
        return parsed;
    }

    private static String requireChecksum(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("checksum must be 64 hex chars");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String clean(RuntimeException error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return error.getClass().getSimpleName() + ": " + message.replace(',', ';').replace('\n', ' ');
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format(Locale.ROOT, "%02x", value & 0xFF));
        }
        return builder.toString();
    }

    private static long percentile(long[] sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        index = Math.max(0, Math.min(sorted.length - 1, index));
        return sorted[index];
    }

    private static double ms(long nanos) {
        return nanos / 1_000_000.0;
    }
}
