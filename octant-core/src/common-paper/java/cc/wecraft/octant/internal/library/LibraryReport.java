package cc.wecraft.octant.internal.library;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 库加载报告。
 *
 * <p>loader 阶段无法把结果放进模块状态表，因此每次启动都写两份报告：
 * report.json 给机器与发布审计，report.yml 给 /octant libs 读取。
 * 两份报告同源生成，避免“命令看到的和日志看到的不一致”。</p>
 *
 * <p>报告本身不能成为启动阻塞点：写失败只记录 warning，继续按已经
 * 决定的加载结果启动；真正决定拒绝启动的是 required 库缺失。</p>
 */
final class LibraryReport {

    private final List<Item> items = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();
    private String mode = "unknown";
    private int lineMaxClassMajor;
    private int effectiveMaxClassMajor;
    private String fatalMessage;

    void configure(String mode, int lineMaxClassMajor, int effectiveMaxClassMajor) {
        this.mode = mode;
        this.lineMaxClassMajor = lineMaxClassMajor;
        this.effectiveMaxClassMajor = effectiveMaxClassMajor;
    }

    Item addItem(LibraryConfig.Entry entry) {
        Item item = new Item(entry);
        items.add(item);
        return item;
    }

    void diagnostic(String code, String message) {
        String line = code + " " + message;
        // 同一个错误可能在下载/离线包/外层降级各记录一次；报告里只保留一条，
        // 避免 /octant libs 出现重复诊断让服主误以为发生了多次故障。
        if (!diagnostics.contains(line)) {
            diagnostics.add(line);
        }
    }

    void fatal(String message) {
        this.fatalMessage = message;
    }

    List<Item> items() {
        return List.copyOf(items);
    }

    List<String> diagnostics() {
        return List.copyOf(diagnostics);
    }

    boolean hasFatal() {
        return fatalMessage != null;
    }

    String fatalMessage() {
        return fatalMessage;
    }

    void write(Path libsDirectory) {
        try {
            Files.createDirectories(libsDirectory);
            Files.writeString(libsDirectory.resolve("report.json"), json(),
                    StandardCharsets.UTF_8);
            Files.writeString(libsDirectory.resolve("report.yml"), yaml(),
                    StandardCharsets.UTF_8);
        } catch (IOException error) {
            // 报告失败不影响已经加载的 jar；下一次启动仍会重新生成。
            System.err.println("[Octant] failed to write library report: " + error.getMessage());
        }
    }

    private String json() {
        StringBuilder out = new StringBuilder(4096);
        out.append("{\n");
        rawField(out, 2, "schema-version", "1", true);
        field(out, 2, "generated-at", DateTimeFormatter.ISO_INSTANT
                .format(Instant.now().atOffset(ZoneOffset.UTC)), true);
        field(out, 2, "mode", mode, true);
        rawField(out, 2, "line-max-class-major", Integer.toString(lineMaxClassMajor), true);
        rawField(out, 2, "effective-max-class-major", Integer.toString(effectiveMaxClassMajor), true);
        out.append("  \"libraries\": [\n");
        for (int index = 0; index < items.size(); index++) {
            Item item = items.get(index);
            out.append("    {\n");
            field(out, 6, "id", item.id, true);
            field(out, 6, "coordinate", item.coordinate, true);
            field(out, 6, "module", item.module, true);
            field(out, 6, "provider", item.provider, true);
            rawField(out, 6, "required", Boolean.toString(item.required), true);
            rawField(out, 6, "bundled", Boolean.toString(item.bundled), true);
            field(out, 6, "status", item.status, true);
            field(out, 6, "source", item.source, true);
            field(out, 6, "path", item.path, true);
            rawField(out, 6, "bytes", Long.toString(item.bytes), true);
            field(out, 6, "expected-sha256", item.expectedSha256, true);
            field(out, 6, "actual-sha256", item.actualSha256, true);
            field(out, 6, "message", item.message, false);
            out.append(index + 1 < items.size() ? "    },\n" : "    }\n");
        }
        out.append("  ],\n");
        out.append("  \"diagnostics\": [\n");
        for (int index = 0; index < diagnostics.size(); index++) {
            out.append("    \"").append(jsonEscape(diagnostics.get(index))).append('"')
                    .append(index + 1 < diagnostics.size() ? ",\n" : "\n");
        }
        out.append("  ],\n");
        field(out, 2, "fatal", fatalMessage == null ? "" : fatalMessage, false);
        out.append("}\n");
        return out.toString();
    }

    private String yaml() {
        StringBuilder out = new StringBuilder(2048);
        out.append("schema-version: 1\n");
        out.append("generated-at: \"").append(yamlEscape(DateTimeFormatter.ISO_INSTANT
                .format(Instant.now().atOffset(ZoneOffset.UTC)))).append("\"\n");
        out.append("mode: \"").append(yamlEscape(mode)).append("\"\n");
        out.append("line-max-class-major: ").append(lineMaxClassMajor).append('\n');
        out.append("effective-max-class-major: ").append(effectiveMaxClassMajor).append('\n');
        out.append("summary: \"").append(yamlEscape(summary())).append("\"\n");
        out.append("libraries:\n");
        if (items.isEmpty()) {
            out.append("  []\n");
        } else {
            for (Item item : items) {
                String line = item.id + " | " + item.coordinate + " | " + item.status
                        + " | " + item.source + " | " + item.module
                        + " | required=" + item.required
                        + (item.message.isBlank() ? "" : " | " + item.message);
                out.append("  - \"").append(yamlEscape(line)).append("\"\n");
            }
        }
        out.append("diagnostics:\n");
        if (diagnostics.isEmpty()) {
            out.append("  []\n");
        } else {
            for (String diagnostic : diagnostics) {
                out.append("  - \"").append(yamlEscape(diagnostic)).append("\"\n");
            }
        }
        out.append("fatal: \"").append(yamlEscape(fatalMessage == null ? "" : fatalMessage))
                .append("\"\n");
        return out.toString();
    }

    private String summary() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Item item : items) {
            counts.merge(item.status, 1, Integer::sum);
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(entry.getKey().toLowerCase(Locale.ROOT))
                    .append('=').append(entry.getValue());
        }
        out.append(", diagnostics=").append(diagnostics.size());
        return out.toString();
    }

    private static void field(StringBuilder out, int indent, String key, String value,
                              boolean comma) {
        out.append(" ".repeat(indent)).append('"').append(jsonEscape(key))
                .append("\": \"").append(jsonEscape(value)).append('"')
                .append(comma ? ",\n" : "\n");
    }

    private static void rawField(StringBuilder out, int indent, String key, String raw,
                                 boolean comma) {
        out.append(" ".repeat(indent)).append('"').append(jsonEscape(key))
                .append("\": ").append(raw)
                .append(comma ? ",\n" : "\n");
    }

    private static String jsonEscape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String yamlEscape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    static final class Item {

        private final String id;
        private final String coordinate;
        private final String module;
        private final String provider;
        private final boolean required;
        private final boolean bundled;
        private final String expectedSha256;
        private String status = "PENDING";
        private String source = "";
        private String path = "";
        private long bytes;
        private String actualSha256 = "";
        private String message = "";

        private Item(LibraryConfig.Entry entry) {
            this.id = entry.id();
            this.coordinate = entry.coordinate();
            this.module = entry.module();
            this.provider = entry.provider();
            this.required = entry.required();
            this.bundled = entry.bundled();
            this.expectedSha256 = entry.sha256();
        }

        void loaded(String status, String source, Path path, long bytes,
                    String actualSha256, String message) {
            this.status = status;
            this.source = source;
            this.path = path == null ? "" : path.toString().replace('\\', '/');
            this.bytes = bytes;
            this.actualSha256 = actualSha256 == null ? "" : actualSha256;
            this.message = message == null ? "" : message;
        }

        void failed(String status, String message) {
            this.status = status;
            this.source = "";
            this.path = "";
            this.bytes = 0;
            this.message = message == null ? "" : message;
        }

        String id() {
            return id;
        }

        String status() {
            return status;
        }

        boolean required() {
            return required;
        }
    }
}
