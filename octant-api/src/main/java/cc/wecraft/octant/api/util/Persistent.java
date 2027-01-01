package cc.wecraft.octant.api.util;

import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/**
 * 持久化数据容器（PDC）的读写小工具。
 *
 * <p>下游给召唤物、异火、影分身打标记时，几乎都会写一遍
 * {@code holder.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, value)}，
 * 再配一套 {@code has/get/has(key, type)} 的空值判断。本类把类型、空值与键列表的
 * 口径固定下来，调用方只关心“标记叫什么、值是什么”。</p>
 *
 * <p>任何实现 {@link PersistentDataHolder} 的对象都能用：实体、{@code ItemMeta}、
 * 方块实体状态、世界等。写入是立即生效并随该对象持久化的；对实体来说，实体卸载后
 * 数据仍跟着实体存档走，不需要额外存储。所有方法对 {@code null} 容器按“没有数据”
 * 处理，不抛异常。</p>
 *
 * <p>类型是严格的：用 {@code getInt} 读一个字符串键不会做任何“尽力转换”，
 * 而是直接返回空。Spigot / Paper 在标签类型与请求类型不符时原生会抛
 * {@link IllegalArgumentException}，本类统一吞掉这类异常并转成“空值”，
 * 所以下游拿错类型的 getter 只会读到空，不会把整条技能链路打断。</p>
 */
public final class Persistent {

    private Persistent() {
    }

    /**
     * 拿到容器本身，供需要 {@code TAG_CONTAINER} 等复杂类型的调用方自行操作。
     */
    public static Optional<PersistentDataContainer> container(PersistentDataHolder holder) {
        if (holder == null) {
            return Optional.empty();
        }
        PersistentDataContainer container = holder.getPersistentDataContainer();
        return Optional.ofNullable(container);
    }

    /**
     * 写入字符串；值为 null 或容器缺失时不做任何事。
     */
    public static void setString(PersistentDataHolder holder, NamespacedKey key, String value) {
        Objects.requireNonNull(key, "key");
        container(holder).ifPresent(data -> {
            if (value == null) {
                data.remove(key);
            } else {
                data.set(key, PersistentDataType.STRING, value);
            }
        });
    }

    /**
     * 写入整数。
     */
    public static void setInt(PersistentDataHolder holder, NamespacedKey key, int value) {
        Objects.requireNonNull(key, "key");
        container(holder).ifPresent(data -> data.set(key, PersistentDataType.INTEGER, value));
    }

    /**
     * 写入长整数，适合存时间戳与 UUID 的低位。
     */
    public static void setLong(PersistentDataHolder holder, NamespacedKey key, long value) {
        Objects.requireNonNull(key, "key");
        container(holder).ifPresent(data -> data.set(key, PersistentDataType.LONG, value));
    }

    /**
     * 写入双精度浮点。
     */
    public static void setDouble(PersistentDataHolder holder, NamespacedKey key, double value) {
        Objects.requireNonNull(key, "key");
        container(holder).ifPresent(data -> data.set(key, PersistentDataType.DOUBLE, value));
    }

    /**
     * 写入单精度浮点，用于与其他插件已经写下的 {@code FLOAT} 键对接。
     */
    public static void setFloat(PersistentDataHolder holder, NamespacedKey key, float value) {
        Objects.requireNonNull(key, "key");
        container(holder).ifPresent(data -> data.set(key, PersistentDataType.FLOAT, value));
    }

    /**
     * 写入布尔。
     */
    public static void setBoolean(PersistentDataHolder holder, NamespacedKey key, boolean value) {
        Objects.requireNonNull(key, "key");
        container(holder).ifPresent(data -> data.set(key, PersistentDataType.BOOLEAN, value));
    }

    /**
     * 读字符串；键不存在或类型不是字符串时返回空。
     */
    public static Optional<String> getString(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        return container(holder)
                .map(data -> read(data, key, PersistentDataType.STRING))
                .map(Optional::ofNullable)
                .orElse(Optional.empty());
    }

    /**
     * 读整数；键不存在或类型不符时返回空。
     */
    public static OptionalInt getInt(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        Integer value = container(holder)
                .map(data -> read(data, key, PersistentDataType.INTEGER))
                .orElse(null);
        return value == null ? OptionalInt.empty() : OptionalInt.of(value);
    }

    /**
     * 读长整数；键不存在或类型不符时返回空。
     */
    public static OptionalLong getLong(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        Long value = container(holder)
                .map(data -> read(data, key, PersistentDataType.LONG))
                .orElse(null);
        return value == null ? OptionalLong.empty() : OptionalLong.of(value);
    }

    /**
     * 读双精度浮点；键不存在或类型不符时返回空。
     */
    public static OptionalDouble getDouble(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        Double value = container(holder)
                .map(data -> read(data, key, PersistentDataType.DOUBLE))
                .orElse(null);
        return value == null ? OptionalDouble.empty() : OptionalDouble.of(value);
    }

    /**
     * 读单精度浮点；键以 {@code DOUBLE} 写入时不会命中，保持类型严格。
     */
    public static OptionalDouble getFloat(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        Float value = container(holder)
                .map(data -> read(data, key, PersistentDataType.FLOAT))
                .orElse(null);
        return value == null ? OptionalDouble.empty() : OptionalDouble.of(value.doubleValue());
    }

    /**
     * 读布尔；键缺失或类型不符时返回 {@code fallback}。
     */
    public static boolean getBoolean(PersistentDataHolder holder, NamespacedKey key, boolean fallback) {
        Objects.requireNonNull(key, "key");
        Boolean value = container(holder)
                .map(data -> read(data, key, PersistentDataType.BOOLEAN))
                .orElse(null);
        return value == null ? fallback : value;
    }

    /**
     * 键是否存在，不限定类型。
     */
    public static boolean has(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        return container(holder).map(data -> data.has(key)).orElse(false);
    }

    /**
     * 删除键；返回是否原本存在。
     */
    public static boolean remove(PersistentDataHolder holder, NamespacedKey key) {
        Objects.requireNonNull(key, "key");
        Optional<PersistentDataContainer> data = container(holder);
        if (data.isEmpty() || !data.get().has(key)) {
            return false;
        }
        data.get().remove(key);
        return true;
    }

    /**
     * 全部键的不可变副本；容器缺失时返回空集合。
     */
    public static Set<NamespacedKey> keys(PersistentDataHolder holder) {
        return container(holder)
                .map(data -> Set.copyOf(data.getKeys()))
                .orElse(Set.of());
    }

    /**
     * 容器是否没有任何键。
     */
    public static boolean isEmpty(PersistentDataHolder holder) {
        return container(holder).map(PersistentDataContainer::isEmpty).orElse(true);
    }

    /**
     * 清空全部键；返回是否原本非空。
     */
    public static boolean clear(PersistentDataHolder holder) {
        Optional<PersistentDataContainer> data = container(holder);
        if (data.isEmpty() || data.get().isEmpty()) {
            return false;
        }
        for (NamespacedKey key : new ArrayList<>(data.get().getKeys())) {
            data.get().remove(key);
        }
        return true;
    }

    /**
     * 把源容器的全部键复制到目标，覆盖同名键；返回成功复制的键数。
     *
     * <p>只复制字符串、整数、长整数、双精度、单精度与布尔六种类型；数组与嵌套容器
     * 不参与复制，需要时用 {@link #container} 自己处理。NBT 里布尔与单字节整数共用
     * 同一种标签，因此外部写下的 {@code BYTE} 键会被当作布尔复制，需要保留原始字节
     * 语义时请直接用容器。</p>
     */
    public static int copy(PersistentDataHolder from, PersistentDataHolder to) {
        return copy(from, to, keys(from));
    }

    /**
     * 只复制指定键；返回成功复制的键数。
     */
    public static int copy(PersistentDataHolder from, PersistentDataHolder to, Collection<NamespacedKey> only) {
        Objects.requireNonNull(only, "only");
        Optional<PersistentDataContainer> source = container(from);
        Optional<PersistentDataContainer> target = container(to);
        if (source.isEmpty() || target.isEmpty()) {
            return 0;
        }
        int copied = 0;
        for (NamespacedKey key : only) {
            if (key == null) {
                continue;
            }
            if (copyOne(source.get(), target.get(), key)) {
                copied++;
            }
        }
        return copied;
    }

    private static boolean copyOne(PersistentDataContainer source, PersistentDataContainer target,
                                   NamespacedKey key) {
        String text = read(source, key, PersistentDataType.STRING);
        if (text != null) {
            target.set(key, PersistentDataType.STRING, text);
            return true;
        }
        Integer integer = read(source, key, PersistentDataType.INTEGER);
        if (integer != null) {
            target.set(key, PersistentDataType.INTEGER, integer);
            return true;
        }
        Long along = read(source, key, PersistentDataType.LONG);
        if (along != null) {
            target.set(key, PersistentDataType.LONG, along);
            return true;
        }
        Double decimal = read(source, key, PersistentDataType.DOUBLE);
        if (decimal != null) {
            target.set(key, PersistentDataType.DOUBLE, decimal);
            return true;
        }
        Float single = read(source, key, PersistentDataType.FLOAT);
        if (single != null) {
            target.set(key, PersistentDataType.FLOAT, single);
            return true;
        }
        Boolean flag = read(source, key, PersistentDataType.BOOLEAN);
        if (flag != null) {
            target.set(key, PersistentDataType.BOOLEAN, flag);
            return true;
        }
        return false;
    }

    /**
     * 按指定类型读一个键，类型不匹配时返回 {@code null} 而不是抛异常。
     *
     * <p>Spigot / Paper 的容器在“键存在但 NBT 标签类型与请求类型不同”时会抛
     * {@link IllegalArgumentException}（例如 {@code IntTag} 不能按 {@code Byte} 读），
     * 而 {@code get} 的返回 null 只表示键不存在。这里把两种“没有”统一成 null，
     * 调用方才敢直接拿来做类型探测。</p>
     */
    private static <P, C> C read(PersistentDataContainer data, NamespacedKey key,
                                 PersistentDataType<P, C> type) {
        try {
            return data.get(key, type);
        } catch (IllegalArgumentException mismatched) {
            return null;
        }
    }

    /**
     * 列出全部键名，便于日志与调试；顺序不保证。
     */
    public static List<String> keyNames(PersistentDataHolder holder) {
        List<String> names = new ArrayList<>();
        for (NamespacedKey key : keys(holder)) {
            names.add(key.toString());
        }
        return List.copyOf(names);
    }
}
