package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.stat.StatContainer;
import cc.wecraft.octant.api.stat.StatDefinition;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatModifier;
import cc.wecraft.octant.api.stat.StatOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 单玩家属性容器。
 *
 * <p>基础值与修饰符都是主线程状态，所有公开方法同步，避免插件异步任务与
 * 主线程同时改容器时出现半更新。计算缓存只缓存最终值，任何写操作都会
 * 清空；读取未命中时按固定顺序即时计算。</p>
 */
final class SimpleStatContainer implements StatContainer {

    private final SimpleStatService service;
    private final UUID playerId;
    private final Map<StatKey, Double> bases = new LinkedHashMap<>();
    private final List<StatModifier> modifiers = new ArrayList<>();
    private final Map<StatKey, Double> cache = new LinkedHashMap<>();
    private final Set<StatKey> changedKeys = new LinkedHashSet<>();
    private long revision;

    SimpleStatContainer(SimpleStatService service, UUID playerId,
                        Map<StatKey, Double> persistedBases) {
        this.service = service;
        this.playerId = playerId;
        this.bases.putAll(persistedBases);
    }

    UUID playerId() {
        return playerId;
    }

    @Override
    public synchronized double base(StatKey key) {
        StatDefinition definition = definition(key);
        return bases.getOrDefault(key, definition.base());
    }

    @Override
    public synchronized double get(StatKey key) {
        Double cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        double value = compute(key);
        cache.put(key, value);
        return value;
    }

    @Override
    public synchronized void setBase(StatKey key, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("stat base must be finite: " + value);
        }
        bases.put(key, value);
        cache.clear();
        markChanged(key);
        persist();
    }

    @Override
    public synchronized void addModifier(StatModifier modifier) {
        // 同一身份替换而不是叠加；装备刷新与重复事件不会把加成算两遍。
        modifiers.removeIf(existing -> existing.sameSlot(modifier));
        modifiers.add(modifier);
        cache.clear();
        markChanged(modifier.key());
    }

    @Override
    public synchronized boolean removeModifier(StatModifier modifier) {
        boolean removed = modifiers.remove(modifier);
        if (removed) {
            cache.clear();
            markChanged(modifier.key());
        }
        return removed;
    }

    @Override
    public synchronized int removeModifiers(String source) {
        String normalized = source == null ? "" : source.trim().toLowerCase(java.util.Locale.ROOT);
        Set<StatKey> touched = new LinkedHashSet<>();
        int removed = 0;
        Iterator<StatModifier> iterator = modifiers.iterator();
        while (iterator.hasNext()) {
            StatModifier modifier = iterator.next();
            if (modifier.source().equals(normalized)) {
                touched.add(modifier.key());
                iterator.remove();
                removed++;
            }
        }
        if (removed > 0) {
            cache.clear();
            touched.forEach(this::markChanged);
        }
        return removed;
    }

    @Override
    public synchronized List<StatModifier> modifiers(StatKey key) {
        List<StatModifier> matched = new ArrayList<>();
        for (StatModifier modifier : modifiers) {
            if (modifier.key().equals(key)) {
                matched.add(modifier);
            }
        }
        matched.sort(Comparator.comparingInt(StatModifier::priority));
        return Collections.unmodifiableList(matched);
    }

    @Override
    public synchronized Set<StatKey> keys() {
        Set<StatKey> keys = new LinkedHashSet<>(service.keys());
        keys.addAll(bases.keySet());
        for (StatModifier modifier : modifiers) {
            keys.add(modifier.key());
        }
        return Collections.unmodifiableSet(keys);
    }

    @Override
    public synchronized void recalculate() {
        cache.clear();
        for (StatKey key : keys()) {
            cache.put(key, compute(key));
        }
    }

    @Override
    public synchronized Map<StatKey, Double> snapshot() {
        Map<StatKey, Double> values = new LinkedHashMap<>();
        for (StatKey key : keys()) {
            values.put(key, get(key));
        }
        return Collections.unmodifiableMap(values);
    }

    @Override
    public synchronized long revision() {
        return revision;
    }

    @Override
    public synchronized Set<StatKey> changedKeys() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(changedKeys));
    }

    @Override
    public synchronized void clearChangedKeys() {
        changedKeys.clear();
    }

    /**
     * 定义注册/覆盖后只重算受影响的键，并把该键标脏。
     *
     * <p>调用方必须已经释放服务锁，避免 container.keys() → service.keys()
     * 与本方法形成锁顺序反转。</p>
     */
    void definitionChanged(StatKey key) {
        synchronized (this) {
            cache.remove(key);
            markChanged(key);
            cache.put(key, compute(key));
        }
    }

    /**
     * 定义被注销后清理该键：移除基础值、全部修饰符与缓存，按默认定义重算并标脏。
     *
     * <p>调用方必须已经释放服务锁，避免 container.keys() → service.keys()
     * 与本方法形成锁顺序反转。</p>
     */
    void keyUnregistered(StatKey key) {
        synchronized (this) {
            boolean changedBase = bases.remove(key) != null;
            modifiers.removeIf(modifier -> modifier.key().equals(key));
            cache.remove(key);
            markChanged(key);
            if (changedBase) {
                persist();
            }
        }
    }

    private void markChanged(StatKey key) {
        revision++;
        changedKeys.add(key);
    }

    /** 模块失效/淘汰容器前调用；仓储缓存同步更新，耐久落盘由 data.flush 保证。 */
    void persist() {
        service.persist(playerId, bases);
    }

    private StatDefinition definition(StatKey key) {
        return service.findDefinition(key).orElseGet(() -> StatDefinition.of(key));
    }

    private double compute(StatKey key) {
        StatDefinition definition = definition(key);
        double flat = 0.0;
        double percent = 0.0;
        for (StatModifier modifier : modifiers(key)) {
            if (modifier.operation() == StatOperation.ADD) {
                flat += modifier.value();
            } else {
                percent += modifier.value();
            }
        }
        double subtotal = bases.getOrDefault(key, definition.base()) + flat;
        if (!Double.isFinite(subtotal)) {
            return subtotal > 0 ? definition.max() : definition.min();
        }
        double result = subtotal * (1.0 + percent);
        if (Double.isNaN(result)) {
            return definition.min();
        }
        if (result == Double.POSITIVE_INFINITY) {
            return definition.max();
        }
        if (result == Double.NEGATIVE_INFINITY) {
            return definition.min();
        }
        return Math.max(definition.min(), Math.min(definition.max(), result));
    }
}
