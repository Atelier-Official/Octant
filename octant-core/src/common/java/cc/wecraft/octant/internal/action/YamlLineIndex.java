package cc.wecraft.octant.internal.action;

import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * YAML 路径到行号的索引。
 *
 * <p>用 SnakeYAML 的 Node mark 而不是自己按缩进猜：映射键、序列项、嵌套
 * pipeline 都能拿到真实行号。路径格式与编译器诊断一致，例如
 * {@code skills.ember.pipeline[2].damage.amount}。</p>
 */
final class YamlLineIndex {

    private YamlLineIndex() {
    }

    static Map<String, Integer> index(Path file) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            Node root = new Yaml().compose(new StringReader(text));
            Map<String, Integer> lines = new LinkedHashMap<>();
            if (root != null) {
                walk(root, "", lines);
            }
            return lines;
        } catch (IOException | RuntimeException error) {
            return Map.of();
        }
    }

    static Map<String, Integer> forPrefix(Map<String, Integer> index, String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return index;
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        String prefixDot = prefix + ".";
        for (Map.Entry<String, Integer> entry : index.entrySet()) {
            String key = entry.getKey();
            if (key.equals(prefix)) {
                result.put("", entry.getValue());
            } else if (key.startsWith(prefixDot)) {
                result.put(key.substring(prefixDot.length()), entry.getValue());
            }
        }
        return result;
    }

    private static void walk(Node node, String path, Map<String, Integer> lines) {
        if (node instanceof MappingNode mapping) {
            for (NodeTuple tuple : mapping.getValue()) {
                String key = scalar(tuple.getKeyNode());
                if (key == null) {
                    continue;
                }
                String child = path.isEmpty() ? key : path + "." + key;
                int line = line(tuple.getKeyNode());
                if (line > 0) {
                    lines.put(child, line);
                }
                walk(tuple.getValueNode(), child, lines);
            }
            return;
        }
        if (node instanceof SequenceNode sequence) {
            int index = 0;
            for (Node item : sequence.getValue()) {
                String child = path + "[" + index + "]";
                int line = line(item);
                if (line > 0) {
                    lines.put(child, line);
                }
                walk(item, child, lines);
                index++;
            }
        }
    }

    private static String scalar(Node node) {
        return node instanceof ScalarNode scalar ? scalar.getValue() : null;
    }

    private static int line(Node node) {
        if (node == null || node.getStartMark() == null) {
            return 0;
        }
        return node.getStartMark().getLine() + 1;
    }
}
