package cc.wecraft.octant.internal.attribute;

import cc.wecraft.octant.api.attribute.AttributeException;
import cc.wecraft.octant.api.attribute.AttributeHandle;
import cc.wecraft.octant.api.attribute.AttributeService;
import cc.wecraft.octant.api.platform.PlatformCapability;
import cc.wecraft.octant.api.platform.PlatformProfile;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Bukkit {@link Registry#ATTRIBUTE} 的属性句柄工厂。
 *
 * <p>不在代码里写 {@code Attribute.MAX_HEALTH} 之类常量：1.21.3 与 26 线
 * 的属性键都经历过改名，按 Registry 的 {@code NamespacedKey} 归一化匹配
 * 可以把差异收在这里，公共源码不需要版本分支。</p>
 *
 * <p>同一属性在服务实例内只创建一个句柄：下游即便每次调用 {@code find}，
 * 也不会丢失句柄内记录的 {@code applied} 来源。该记录仍是进程内的，
 * 服务重启或重新加载后会丢失。</p>
 */
public final class SimpleAttributeService implements AttributeService {

    private final Map<String, Attribute> attributes = new LinkedHashMap<>();
    private final Map<Attribute, SimpleAttributeHandle> handles = new ConcurrentHashMap<>();
    private final boolean attributeApplyAllowed;

    public SimpleAttributeService(PlatformProfile platform) {
        this.attributeApplyAllowed = platform != null
                && platform.supports(PlatformCapability.ATTRIBUTE_APPLY);
        for (Attribute attribute : Registry.ATTRIBUTE) {
            String normalized = normalize(attribute.getKey().getKey());
            attributes.putIfAbsent(normalized, attribute);
        }
    }

    @Override
    public Optional<AttributeHandle> find(String key) {
        String normalized = normalizeKey(key);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        Attribute attribute = attributes.get(normalized);
        if (attribute == null && normalized.startsWith("generic_")) {
            attribute = attributes.get(normalized.substring("generic_".length()));
        }
        if (attribute == null && !normalized.startsWith("generic_")) {
            attribute = attributes.get("generic_" + normalized);
        }
        return Optional.ofNullable(attribute)
                .map(value -> handles.computeIfAbsent(value,
                        attributeValue -> new SimpleAttributeHandle(attributeValue, attributeApplyAllowed)));
    }

    private static String normalizeKey(String key) {
        String value = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        int colon = value.indexOf(':');
        if (colon >= 0) {
            value = value.substring(colon + 1);
        }
        return normalize(value);
    }

    private static String normalize(String key) {
        return key.replace('.', '_').replace('-', '_');
    }

    /** 供诊断日志使用：当前服务端可见的属性键数量。 */
    public int size() {
        return attributes.size();
    }

    /** 单个句柄：只持有 Attribute 对象，不把实例或修饰符类型外泄。 */
    private static final class SimpleAttributeHandle implements AttributeHandle {

        private final Attribute attribute;
        private final String key;
        private final boolean attributeApplyAllowed;
        /** 本句柄写过的来源；用于从 foreignModifiers 中排除自己。 */
        private final Map<UUID, Set<NamespacedKey>> applied = new HashMap<>();

        private SimpleAttributeHandle(Attribute attribute, boolean attributeApplyAllowed) {
            this.attribute = attribute;
            this.key = attribute.getKey().getKey();
            this.attributeApplyAllowed = attributeApplyAllowed;
        }

        @Override
        public String key() {
            return key;
        }

        @Override
        public double base(UUID player) {
            return instance(player).getBaseValue();
        }

        @Override
        public void apply(UUID player, NamespacedKey source, double value) {
            if (!attributeApplyAllowed) {
                throw new AttributeException(AttributeException.Reason.ATTRIBUTE_APPLY_DISABLED,
                        "platform does not allow native attribute writes: " + key);
            }
            if (!Double.isFinite(value)) {
                throw new AttributeException(AttributeException.Reason.ILLEGAL_VALUE,
                        "attribute value must be finite: " + value);
            }
            if (source == null) {
                throw new IllegalArgumentException("source must not be null");
            }
            AttributeInstance instance = instance(player);
            remove(instance, source);
            instance.addModifier(new AttributeModifier(source, value,
                    AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
            applied.computeIfAbsent(player, ignored -> new HashSet<>()).add(source);
        }

        @Override
        public void remove(UUID player, NamespacedKey source) {
            if (source == null) {
                throw new IllegalArgumentException("source must not be null");
            }
            remove(instance(player), source);
            Set<NamespacedKey> sources = applied.get(player);
            if (sources != null) {
                sources.remove(source);
                if (sources.isEmpty()) {
                    applied.remove(player);
                }
            }
        }

        @Override
        public List<NamespacedKey> foreignModifiers(UUID player) {
            Set<NamespacedKey> ours = applied.getOrDefault(player, Set.of());
            List<NamespacedKey> foreign = new ArrayList<>();
            for (AttributeModifier modifier : instance(player).getModifiers()) {
                NamespacedKey source = modifier.getKey();
                if (source == null) {
                    source = NamespacedKey.fromString("legacy:" + modifier.getUniqueId());
                }
                if (source != null && !ours.contains(source)) {
                    foreign.add(source);
                }
            }
            return List.copyOf(foreign);
        }

        private AttributeInstance instance(UUID player) {
            if (player == null) {
                throw new IllegalArgumentException("player must not be null");
            }
            Player online = Bukkit.getPlayer(player);
            if (online == null) {
                throw new AttributeException(AttributeException.Reason.PLAYER_OFFLINE,
                        "player is offline: " + player);
            }
            AttributeInstance instance = online.getAttribute(attribute);
            if (instance == null) {
                throw new AttributeException(AttributeException.Reason.ATTRIBUTE_UNAVAILABLE,
                        "entity does not support attribute " + key);
            }
            return instance;
        }

        private void remove(AttributeInstance instance, NamespacedKey source) {
            for (AttributeModifier modifier : List.copyOf(instance.getModifiers())) {
                if (source.equals(modifier.getKey())) {
                    instance.removeModifier(modifier);
                }
            }
        }
    }
}
