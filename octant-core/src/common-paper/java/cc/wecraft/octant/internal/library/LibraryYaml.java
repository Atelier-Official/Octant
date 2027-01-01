package cc.wecraft.octant.internal.library;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * libraries.yml 专用的轻量 YAML 读取器。
 *
 * <p>loader 阶段不能依赖 Bukkit 的 YamlConfiguration：那需要完整的
 * Paper 插件类加载环境，而当前正处在“类路径还没准备好”的阶段。
 * 直接引入 SnakeYAML 又会让核心多一个第三方构件，和“最小闭包”
 * 的目标冲突。这里只实现 libraries.yml 实际使用的子集：缩进映射、
 * 列表、字符串、整数、浮点、布尔和注释。</p>
 *
 * <p>这不是通用 YAML：不支持锚点、合并键、多文档、流式集合和复杂转义。
 * 遇到不支持的结构会给出带行号的错误，而不是猜测语义。libraries.yml
 * 的 schema 本身很小，这种“窄解析器”比引入完整 YAML 更可控。</p>
 */
final class LibraryYaml {

    private LibraryYaml() {
    }

    static Map<String, Object> parse(String text, String source) {
        List<Line> lines = new ArrayList<>();
        String[] rawLines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int index = 0; index < rawLines.length; index++) {
            String raw = stripComment(rawLines[index]);
            if (raw.isBlank()) {
                continue;
            }
            if (raw.equals("---") || raw.equals("...")) {
                continue;
            }
            int indent = 0;
            while (indent < raw.length() && raw.charAt(indent) == ' ') {
                indent++;
            }
            if (indent < raw.length() && raw.charAt(indent) == '\t') {
                throw new LibraryException("LIB001", source + ":" + (index + 1)
                        + " 不允许使用 Tab 缩进，请改成空格");
            }
            String content = raw.substring(indent).trim();
            if (content.isEmpty()) {
                continue;
            }
            lines.add(new Line(indent, content, index + 1));
        }
        if (lines.isEmpty()) {
            throw new LibraryException("LIB001", source + " 是空文件");
        }
        Parser parser = new Parser(lines, source);
        Object root = parser.parseBlock(lines.get(0).indent);
        if (parser.index != lines.size()) {
            Line leftover = lines.get(parser.index);
            throw new LibraryException("LIB001", source + ":" + leftover.number
                    + " 缩进层级不一致");
        }
        if (!(root instanceof Map<?, ?> map)) {
            throw new LibraryException("LIB001", source + " 顶层必须是映射");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> typed = (Map<String, Object>) map;
        return typed;
    }

    private static String stripComment(String line) {
        boolean single = false;
        boolean doubleQuote = false;
        boolean escaped = false;
        for (int index = 0; index < line.length(); index++) {
            char value = line.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (value == '\\' && doubleQuote) {
                escaped = true;
                continue;
            }
            if (value == '\'' && !doubleQuote) {
                single = !single;
                continue;
            }
            if (value == '"' && !single) {
                doubleQuote = !doubleQuote;
                continue;
            }
            if (value == '#' && !single && !doubleQuote) {
                return line.substring(0, index);
            }
        }
        return line;
    }

    private record Line(int indent, String content, int number) {
    }

    private static final class Parser {

        private final List<Line> lines;
        private final String source;
        private int index;

        private Parser(List<Line> lines, String source) {
            this.lines = lines;
            this.source = source;
        }

        private Object parseBlock(int indent) {
            Line line = current();
            if (line.content.startsWith("-")) {
                return parseList(indent);
            }
            return parseMap(indent);
        }

        private Map<String, Object> parseMap(int indent) {
            Map<String, Object> result = new LinkedHashMap<>();
            while (index < lines.size()) {
                Line line = current();
                if (line.indent < indent) {
                    break;
                }
                if (line.indent > indent) {
                    throw error(line, "缩进过深");
                }
                if (line.content.startsWith("-")) {
                    throw error(line, "映射中不允许直接出现列表项");
                }
                int colon = findColon(line.content);
                if (colon < 0) {
                    throw error(line, "缺少 key: value 的冒号");
                }
                String key = unquote(line.content.substring(0, colon).trim(), line);
                String rest = line.content.substring(colon + 1).trim();
                index++;
                if (rest.isEmpty()) {
                    if (index < lines.size() && current().indent > indent) {
                        result.put(key, parseBlock(current().indent));
                    } else {
                        result.put(key, "");
                    }
                } else {
                    result.put(key, scalar(rest, line));
                }
            }
            return result;
        }

        private List<Object> parseList(int indent) {
            List<Object> result = new ArrayList<>();
            while (index < lines.size()) {
                Line line = current();
                if (line.indent < indent) {
                    break;
                }
                if (line.indent != indent) {
                    throw error(line, "列表项缩进不一致");
                }
                if (!line.content.startsWith("-")) {
                    break;
                }
                String rest = line.content.substring(1).trim();
                index++;
                if (rest.isEmpty()) {
                    if (index < lines.size() && current().indent > indent) {
                        result.add(parseBlock(current().indent));
                    } else {
                        result.add("");
                    }
                    continue;
                }
                int colon = findColon(rest);
                if (colon < 0) {
                    result.add(scalar(rest, line));
                    if (index < lines.size() && current().indent > indent) {
                        throw error(current(), "标量列表项后面不能继续缩进");
                    }
                    continue;
                }

                // 列表项本身是一个映射："- id: central" 后面的
                // "url: ..." 与列表项同属一个映射，逻辑缩进为 indent + 2。
                Map<String, Object> item = new LinkedHashMap<>();
                String key = unquote(rest.substring(0, colon).trim(), line);
                String value = rest.substring(colon + 1).trim();
                int itemIndent = indent + 2;
                if (value.isEmpty()) {
                    if (index < lines.size() && current().indent > itemIndent) {
                        item.put(key, parseBlock(current().indent));
                    } else {
                        item.put(key, "");
                    }
                } else {
                    item.put(key, scalar(value, line));
                }
                if (index < lines.size() && current().indent > indent) {
                    if (current().indent != itemIndent) {
                        throw error(current(), "列表项字段缩进应为 " + itemIndent + " 个空格");
                    }
                    item.putAll(parseMap(itemIndent));
                }
                result.add(item);
            }
            return result;
        }

        private Object scalar(String raw, Line line) {
            String value = raw.trim();
            if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
                return unescapeDouble(value.substring(1, value.length() - 1), line);
            }
            if (value.startsWith("'") && value.endsWith("'") && value.length() >= 2) {
                return value.substring(1, value.length() - 1).replace("''", "'");
            }
            if (value.equals("null") || value.equals("~")) {
                return null;
            }
            if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false")) {
                return Boolean.parseBoolean(value);
            }
            if (value.matches("-?\\d+")) {
                try {
                    return Long.parseLong(value);
                } catch (NumberFormatException ignored) {
                    // 超出 long 的数字按字符串保留，由字段校验给出精确错误。
                }
            }
            if (value.matches("-?\\d+\\.\\d+")) {
                try {
                    return Double.parseDouble(value);
                } catch (NumberFormatException ignored) {
                    // 同上。
                }
            }
            return value;
        }

        private String unescapeDouble(String value, Line line) {
            StringBuilder out = new StringBuilder(value.length());
            boolean escaped = false;
            for (int index = 0; index < value.length(); index++) {
                char current = value.charAt(index);
                if (!escaped) {
                    if (current == '\\') {
                        escaped = true;
                    } else {
                        out.append(current);
                    }
                    continue;
                }
                switch (current) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    default -> throw error(line, "不支持的字符串转义: \\" + current);
                }
                escaped = false;
            }
            if (escaped) {
                throw error(line, "字符串以未完成的反斜杠结尾");
            }
            return out.toString();
        }

        private String unquote(String value, Line line) {
            if (value.isEmpty()) {
                throw error(line, "键名不能为空");
            }
            if ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("'") && value.endsWith("'"))) {
                Object scalar = scalar(value, line);
                return String.valueOf(scalar);
            }
            return value;
        }

        private int findColon(String value) {
            boolean single = false;
            boolean doubleQuote = false;
            boolean escaped = false;
            for (int index = 0; index < value.length(); index++) {
                char current = value.charAt(index);
                if (escaped) {
                    escaped = false;
                    continue;
                }
                if (current == '\\' && doubleQuote) {
                    escaped = true;
                    continue;
                }
                if (current == '\'' && !doubleQuote) {
                    single = !single;
                    continue;
                }
                if (current == '"' && !single) {
                    doubleQuote = !doubleQuote;
                    continue;
                }
                if (current == ':' && !single && !doubleQuote) {
                    return index;
                }
            }
            return -1;
        }

        private Line current() {
            return lines.get(index);
        }

        private LibraryException error(Line line, String message) {
            return new LibraryException("LIB001", source + ":" + line.number + " " + message);
        }
    }
}
