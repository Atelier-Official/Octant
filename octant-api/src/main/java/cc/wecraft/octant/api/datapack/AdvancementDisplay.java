package cc.wecraft.octant.api.datapack;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 进度显示信息。字段全部可选，未设置的字段不会写入 JSON。
 *
 * <p>标题/描述使用普通文本；需要 translate/富文本时仍可用 raw JSON。这里优先
 * 让插件作者用最少代码生成合法进度，而不是覆盖 Adventure 的全部组件能力。</p>
 */
public final class AdvancementDisplay {

    private final String title;
    private final String description;
    private final String icon;
    private final String frame;
    private final String background;
    private final Boolean showToast;
    private final Boolean announceToChat;
    private final Boolean hidden;

    private AdvancementDisplay(Builder builder) {
        this.title = builder.title;
        this.description = builder.description;
        this.icon = builder.icon;
        this.frame = builder.frame;
        this.background = builder.background;
        this.showToast = builder.showToast;
        this.announceToChat = builder.announceToChat;
        this.hidden = builder.hidden;
    }

    public static Builder builder() {
        return new Builder();
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        if (title != null) {
            json.put("title", title);
        }
        if (description != null) {
            json.put("description", description);
        }
        if (icon != null) {
            // 1.21+ 的 advancement display icon 是物品对象，不是字符串：
            // {"icon":{"id":"minecraft:apple"}}。写成 "icon":"minecraft:apple"
            // 会被数据包校验器/服务端拒绝。
            json.put("icon", Map.of("id", icon));
        }
        if (frame != null) {
            json.put("frame", frame);
        }
        if (background != null) {
            json.put("background", background);
        }
        if (showToast != null) {
            json.put("show_toast", showToast);
        }
        if (announceToChat != null) {
            json.put("announce_to_chat", announceToChat);
        }
        if (hidden != null) {
            json.put("hidden", hidden);
        }
        return json;
    }

    public static final class Builder {

        private String title;
        private String description;
        private String icon;
        private String frame;
        private String background;
        private Boolean showToast;
        private Boolean announceToChat;
        private Boolean hidden;

        private Builder() {
        }

        public Builder title(String title) {
            this.title = text(title, "title");
            return this;
        }

        public Builder description(String description) {
            this.description = text(description, "description");
            return this;
        }

        public Builder icon(String itemId) {
            this.icon = text(itemId, "icon");
            return this;
        }

        public Builder frame(String frame) {
            String value = text(frame, "frame");
            if (!"task".equals(value) && !"goal".equals(value) && !"challenge".equals(value)) {
                throw new IllegalArgumentException("advancement frame must be task, goal or challenge: " + frame);
            }
            this.frame = value;
            return this;
        }

        public Builder background(String texture) {
            this.background = text(texture, "background");
            return this;
        }

        public Builder showToast(boolean showToast) {
            this.showToast = showToast;
            return this;
        }

        public Builder announceToChat(boolean announceToChat) {
            this.announceToChat = announceToChat;
            return this;
        }

        public Builder hidden(boolean hidden) {
            this.hidden = hidden;
            return this;
        }

        public AdvancementDisplay build() {
            return new AdvancementDisplay(this);
        }

        private static String text(String value, String field) {
            String text = Objects.requireNonNullElse(value, "").trim();
            if (text.isEmpty()) {
                throw new IllegalArgumentException("advancement display " + field + " must not be blank");
            }
            return text;
        }
    }
}
