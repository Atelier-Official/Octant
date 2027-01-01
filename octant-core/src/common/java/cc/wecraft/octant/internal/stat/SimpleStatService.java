package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.data.DataService;
import cc.wecraft.octant.api.data.PlayerDataStore;
import cc.wecraft.octant.api.stat.StatContainer;
import cc.wecraft.octant.api.stat.StatContributionSink;
import cc.wecraft.octant.api.stat.StatContributor;
import cc.wecraft.octant.api.stat.StatDefinition;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatModifier;
import cc.wecraft.octant.api.stat.StatOperation;
import cc.wecraft.octant.api.stat.StatService;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * stat 模块默认实现：定义表 + 按玩家的 LRU 容器缓存。
 *
 * <p>基础值写入 data 模块的 {@code octant.stat} 域；修饰符只存在内存。
 * 容器缓存使用访问顺序的 {@link LinkedHashMap}，超过上限时淘汰最久未使用的
 * 容器，淘汰前先把基础值写回仓储。玩家退出、切服时由模块主动
 * {@link #invalidate(UUID)}，因此正常路径不会依赖 LRU 兜底。</p>
 *
 * <p>属性贡献者按稳定的 source 注册：注册/替换只影响该来源，刷新时先移除全部
 * 已注册来源再按注册顺序重放；新容器创建后自动应用全部贡献者。贡献者回调异常
 * 记录 warning 并跳过本次贡献，不向外抛出。</p>
 *
 * <p>注销定义时删除定义并通知全部已缓存容器清理该键的基础值、修饰符与缓存，
 * 之后按默认定义重算；重新注册不会恢复旧基础值。</p>
 */
public final class SimpleStatService implements StatService {

    private static final Pattern CONTRIBUTOR_SOURCE = Pattern.compile("[a-z0-9_.:-]{1,96}");

    private final Logger logger;
    private final DataService data;
    private final PlayerDataStore<StatState> store;
    private final Map<StatKey, StatDefinition> definitions = new LinkedHashMap<>();
    private final Map<String, StatContributor> contributors = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, SimpleStatContainer> containers =
            new LinkedHashMap<>(16, 0.75f, true);
    private final int maximumContainers;

    public SimpleStatService(Logger logger, DataService data, int maximumContainers) {
        this.logger = logger;
        this.data = data;
        if (maximumContainers < 1) {
            throw new IllegalArgumentException("stat cache maximum must be >= 1");
        }
        this.maximumContainers = maximumContainers;
        this.store = data.store(DataDomain.of("octant.stat"))
                .players(StatState.class, new StatStateCodec());
    }

    @Override
    public void registerKey(StatDefinition definition) {
        List<SimpleStatContainer> affected;
        synchronized (this) {
            definitions.put(definition.key(), definition);
            affected = new ArrayList<>(containers.values());
        }
        // 不在 service 锁内回调容器，避免与 container.keys() -> service.keys()
        // 形成锁顺序反转。只为被覆盖的定义重算并标脏。
        affected.forEach(container -> container.definitionChanged(definition.key()));
    }

    @Override
    public synchronized Optional<StatDefinition> definition(StatKey key) {
        return Optional.ofNullable(definitions.get(key));
    }

    @Override
    public synchronized Set<StatKey> keys() {
        return Set.copyOf(new LinkedHashSet<>(definitions.keySet()));
    }

    @Override
    public Optional<StatDefinition> unregisterKey(StatKey key) {
        Objects.requireNonNull(key, "key");
        StatDefinition removed;
        List<SimpleStatContainer> affected;
        synchronized (this) {
            removed = definitions.remove(key);
            affected = new ArrayList<>(containers.values());
        }
        if (removed == null) {
            return Optional.empty();
        }
        // 容器重算需要读取其余定义，放在 service 锁外执行，避免锁顺序反转。
        affected.forEach(container -> container.keyUnregistered(key));
        return Optional.of(removed);
    }

    @Override
    public StatContainer container(UUID playerId) {
        if (playerId == null) {
            throw new IllegalArgumentException("playerId must not be null");
        }
        SimpleStatContainer created;
        synchronized (this) {
            SimpleStatContainer existing = containers.get(playerId);
            if (existing != null) {
                return existing;
            }
            evictIfNeeded();
            StatState state = load(playerId);
            created = new SimpleStatContainer(this, playerId, state.bases());
            containers.put(playerId, created);
        }
        // 贡献者回调可能读取定义或再次取容器，放在 service 锁外执行，避免长时间持锁。
        applyAllContributors(created);
        return created;
    }

    @Override
    public synchronized void invalidate(UUID playerId) {
        SimpleStatContainer removed = containers.remove(playerId);
        if (removed != null) {
            removed.persist();
        }
    }

    @Override
    public synchronized void invalidateAll() {
        containers.values().forEach(SimpleStatContainer::persist);
        containers.clear();
    }

    @Override
    public void flush() {
        data.flush();
    }

    @Override
    public void registerContributor(StatContributor contributor) {
        Objects.requireNonNull(contributor, "contributor");
        String source = normalizeContributorSource(contributor.source());
        List<SimpleStatContainer> affected;
        synchronized (this) {
            contributors.put(source, contributor);
            affected = new ArrayList<>(containers.values());
        }
        for (SimpleStatContainer container : affected) {
            container.removeModifiers(source);
            applyContributor(container, contributor, source);
        }
    }

    @Override
    public void unregisterContributor(String source) {
        if (source == null) {
            return;
        }
        String normalized = normalizeContributorSource(source);
        List<SimpleStatContainer> affected;
        synchronized (this) {
            contributors.remove(normalized);
            affected = new ArrayList<>(containers.values());
        }
        affected.forEach(container -> container.removeModifiers(normalized));
    }

    @Override
    public void refreshContributors(UUID playerId) {
        if (playerId == null) {
            throw new IllegalArgumentException("playerId must not be null");
        }
        SimpleStatContainer container;
        List<StatContributor> registered;
        Set<String> sources;
        synchronized (this) {
            container = containers.get(playerId);
            if (container == null) {
                return;
            }
            registered = List.copyOf(contributors.values());
            sources = Set.copyOf(contributors.keySet());
        }
        sources.forEach(container::removeModifiers);
        registered.forEach(contributor -> applyContributor(container, contributor,
                normalizeContributorSource(contributor.source())));
    }

    private void applyAllContributors(SimpleStatContainer container) {
        List<StatContributor> registered;
        synchronized (this) {
            registered = List.copyOf(contributors.values());
        }
        registered.forEach(contributor -> applyContributor(container, contributor,
                normalizeContributorSource(contributor.source())));
    }

    private void applyContributor(SimpleStatContainer container,
                                  StatContributor contributor,
                                  String source) {
        ContributionSink sink = new ContributionSink(source);
        try {
            contributor.contribute(container.playerId(), sink);
        } catch (RuntimeException error) {
            logger.log(Level.WARNING, "Stat contributor '" + source
                    + "' failed for " + container.playerId() + "; contribution skipped", error);
            return;
        }
        for (StatModifier modifier : sink.modifiers()) {
            container.addModifier(modifier);
        }
    }

    private static String normalizeContributorSource(String source) {
        String normalized = Objects.requireNonNullElse(source, "")
                .trim()
                .toLowerCase(Locale.ROOT);
        if (!CONTRIBUTOR_SOURCE.matcher(normalized).matches()) {
            throw new IllegalArgumentException("invalid stat contributor source: " + source);
        }
        return normalized;
    }

    /** 先收集后提交；贡献者抛异常时不会留下半套加成。 */
    private static final class ContributionSink implements StatContributionSink {

        private final String source;
        private final List<StatModifier> modifiers = new ArrayList<>();

        private ContributionSink(String source) {
            this.source = source;
        }

        @Override
        public void add(StatKey key, StatOperation operation, double value) {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("stat contribution value must be finite");
            }
            modifiers.add(new StatModifier(key, operation, value, source, 0));
        }

        private List<StatModifier> modifiers() {
            return List.copyOf(modifiers);
        }
    }

    /** 容器查询定义；未注册时返回空，容器按默认定义 0/无界处理。 */
    synchronized Optional<StatDefinition> findDefinition(StatKey key) {
        return Optional.ofNullable(definitions.get(key));
    }

    /** 容器写入基础值时调用；仓储内部异步落盘，flush 是耐久边界。 */
    void persist(UUID playerId, Map<StatKey, Double> bases) {
        store.save(playerId, new StatState(bases));
    }

    /** 诊断用：当前缓存容器数。 */
    public synchronized int cachedContainers() {
        return containers.size();
    }

    private void evictIfNeeded() {
        if (containers.size() < maximumContainers) {
            return;
        }
        Iterator<Map.Entry<UUID, SimpleStatContainer>> iterator =
                containers.entrySet().iterator();
        if (iterator.hasNext()) {
            Map.Entry<UUID, SimpleStatContainer> eldest = iterator.next();
            eldest.getValue().persist();
            iterator.remove();
        }
    }

    private StatState load(UUID playerId) {
        try {
            return store.find(playerId).orElse(StatState.EMPTY);
        } catch (DataException error) {
            // 单个玩家数据坏掉不应阻止整个模块启动；保留空状态并在日志中留下可追踪记录。
            logger.log(Level.WARNING, "Cannot load stat state for " + playerId
                    + ", starting empty", error);
            return StatState.EMPTY;
        }
    }
}
