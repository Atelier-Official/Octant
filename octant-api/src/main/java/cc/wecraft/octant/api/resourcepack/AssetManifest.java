package cc.wecraft.octant.api.resourcepack;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 资源包资产清单（manifest v1）。
 *
 * <p>清单声明“这个资源包里有哪些作品级资产”：清单 ID、展示标题与按顺序排列的
 * 物品条目。ID 必须匹配 {@code [a-z0-9_.-]{1,64}}，清单至少包含一件物品，
 * 且物品 ID 不可重复。清单只描述资产，不负责打包；打包仍走
 * {@link ResourcePackBuilder} 或下游已有流程。</p>
 */
public record AssetManifest(String id, String title, List<AssetItem> items) {

    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final int MAX_TITLE = 128;

    public AssetManifest {
        id = requireText(id, "manifest id");
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid manifest id: " + id);
        }
        title = requireText(title, "manifest title");
        if (title.length() > MAX_TITLE) {
            throw new IllegalArgumentException("manifest title is longer than " + MAX_TITLE
                    + " characters");
        }
        Objects.requireNonNull(items, "items");
        List<AssetItem> copy = List.copyOf(items);
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("asset manifest must contain at least one item");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (AssetItem item : copy) {
            if (!seen.add(item.id())) {
                throw new IllegalArgumentException("duplicate asset id: " + item.id());
            }
        }
        items = copy;
    }

    /** 清单包含的物品数量。 */
    public int size() {
        return items.size();
    }

    private static String requireText(String value, String field) {
        String text = Objects.requireNonNullElse(value, "").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return text;
    }
}
