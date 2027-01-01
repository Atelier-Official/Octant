package cc.wecraft.octant.cli;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 离线读取一个 YAML 文件：安全构造（不实例化任意类型）、重复键检测、
 * 路径→行号索引，并把结果归一化为 String 键的 Map/List/标量。
 */
final class YamlDocument {

    private static final int MAX_CODE_POINTS = 4 * 1024 * 1024;

    private final boolean valid;
    private final Map<String, Object> root;
    private final Map<String, Integer> lines;
    private final List<LintIssue> issues;

    private YamlDocument(boolean valid, Map<String, Object> root, Map<String, Integer> lines, List<LintIssue> issues) {
        this.valid = valid;
        this.root = root;
        this.lines = lines;
        this.issues = issues;
    }

    static YamlDocument load(Path file, String relative) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (Exception error) {
            return failure(relative, "LINT_YAML", 0, "", "无法读取文件：" + error.getMessage());
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        options.setCodePointLimit(MAX_CODE_POINTS);
        Yaml yaml = new Yaml(new SafeConstructor(options));

        List<LintIssue> issues = new ArrayList<>();
        Map<String, Integer> lineIndex = new LinkedHashMap<>();
        Node node;
        try {
            node = yaml.compose(new java.io.StringReader(text));
        } catch (MarkedYAMLException error) {
            int line = error.getProblemMark() == null ? 0 : error.getProblemMark().getLine() + 1;
            String detail = error.getProblem() == null ? error.getMessage() : error.getProblem();
            return failure(relative, "LINT_YAML", line, "", "YAML 语法错误：" + detail);
        } catch (RuntimeException error) {
            return failure(relative, "LINT_YAML", 0, "", "YAML 解析失败：" + error.getMessage());
        }
        if (node == null) {
            return failure(relative, "LINT_YAML", 1, "", "文件为空，缺少 YAML 映射");
        }
        if (node instanceof ScalarNode scalar && "null".equals(scalar.getTag().getValue())) {
            return failure(relative, "LINT_YAML", line(node), "", "文件为空，缺少 YAML 映射");
        }
        if (!(node instanceof MappingNode)) {
            return failure(relative, "LINT_YAML", line(node), "", "YAML 根必须是映射");
        }
        walk(node, "", lineIndex, issues, relative);
        if (!issues.isEmpty()) {
            return new YamlDocument(false, Map.of(), lineIndex, List.copyOf(issues));
        }

        Object loaded;
        try {
            loaded = yaml.load(text);
        } catch (MarkedYAMLException error) {
            int line = error.getProblemMark() == null ? 0 : error.getProblemMark().getLine() + 1;
            String detail = error.getProblem() == null ? error.getMessage() : error.getProblem();
            return failure(relative, "LINT_YAML", line, "", "YAML 语法错误：" + detail);
        } catch (RuntimeException error) {
            return failure(relative, "LINT_YAML", 0, "", "YAML 解析失败：" + error.getMessage());
        }
        Object normalized = normalize(loaded);
        if (!(normalized instanceof Map<?, ?> rawMap)) {
            return failure(relative, "LINT_YAML", 1, "", "YAML 根必须是映射");
        }
        Map<String, Object> rootMap = stringMap(rawMap);
        if (rootMap == null) {
            return failure(relative, "LINT_YAML", 1, "", "YAML 映射的键必须是字符串");
        }
        return new YamlDocument(true, rootMap, lineIndex, List.of());
    }

    private static YamlDocument failure(String file, String code, int line, String path, String message) {
        return new YamlDocument(false, Map.of(), Map.of(),
                List.of(LintIssue.error(code, file, path, line, message)));
    }

    private static void walk(Node node, String path, Map<String, Integer> lines,
                             List<LintIssue> issues, String file) {
        if (node instanceof MappingNode mapping) {
            Map<String, Integer> seen = new LinkedHashMap<>();
            for (NodeTuple tuple : mapping.getValue()) {
                Node keyNode = tuple.getKeyNode();
                if (!(keyNode instanceof ScalarNode scalar)) {
                    issues.add(LintIssue.error("LINT_YAML", file, path, line(keyNode),
                            "映射键必须是标量字符串"));
                    continue;
                }
                String key = scalar.getValue();
                String child = path.isEmpty() ? key : path + "." + key;
                int line = line(keyNode);
                Integer firstLine = seen.putIfAbsent(key, line);
                if (firstLine != null) {
                    issues.add(LintIssue.error("LINT_DUPLICATE_KEY", file, child, line,
                            "YAML 映射键重复：" + key + "（首次出现在第 " + firstLine + " 行）",
                            "删除重复键，保留唯一配置"));
                    continue;
                }
                if (line > 0) {
                    lines.put(child, line);
                }
                walk(tuple.getValueNode(), child, lines, issues, file);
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
                walk(item, child, lines, issues, file);
                index++;
            }
        }
    }

    private static Object normalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), normalize(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                result.add(normalize(item));
            }
            return result;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> stringMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                return null;
            }
            result.put((String) entry.getKey(), entry.getValue());
        }
        return result;
    }

    private static int line(Node node) {
        if (node == null || node.getStartMark() == null) {
            return 0;
        }
        return node.getStartMark().getLine() + 1;
    }

    boolean valid() {
        return valid;
    }

    Map<String, Object> root() {
        return root;
    }

    List<LintIssue> issues() {
        return issues;
    }

    Map<String, Integer> lines() {
        return lines;
    }

    int lineOf(String path) {
        if (path == null || path.isEmpty()) {
            return 1;
        }
        String current = path;
        while (!current.isEmpty()) {
            Integer line = lines.get(current);
            if (line != null) {
                return line;
            }
            int dot = current.lastIndexOf('.');
            if (dot <= 0) {
                break;
            }
            current = current.substring(0, dot);
        }
        Integer line = lines.get(current);
        return line == null ? 1 : line;
    }

    /** 截取某个前缀下的子索引，去掉前缀（与运行时 YamlLineIndex.forPrefix 一致）。 */
    Map<String, Integer> forPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return lines;
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        String prefixDot = prefix + ".";
        for (Map.Entry<String, Integer> entry : lines.entrySet()) {
            String key = entry.getKey();
            if (key.equals(prefix)) {
                result.put("", entry.getValue());
            } else if (key.startsWith(prefixDot)) {
                result.put(key.substring(prefixDot.length()), entry.getValue());
            }
        }
        return result;
    }
}
