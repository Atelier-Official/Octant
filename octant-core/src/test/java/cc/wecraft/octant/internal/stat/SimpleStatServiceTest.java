package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.data.DataDomain;
import cc.wecraft.octant.api.stat.StatContainer;
import cc.wecraft.octant.api.stat.StatContributionSink;
import cc.wecraft.octant.api.stat.StatContributor;
import cc.wecraft.octant.api.stat.StatDefinition;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatModifier;
import cc.wecraft.octant.api.stat.StatOperation;
import cc.wecraft.octant.api.stat.StatService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SimpleStatService} 与 {@link SimpleStatContainer} 的纯 JVM 单测：
 * 计算顺序与钳制、修饰符槽位替换与移除、定义注册/覆盖/注销、基础值持久化、
 * LRU 淘汰、失效重载与属性贡献者。
 */
class SimpleStatServiceTest {

    private static final DataDomain DOMAIN = DataDomain.of("octant.stat");
    private static final StatKey POWER = StatKey.parse("octant:attack-power");
    private static final StatKey CRIT = StatKey.parse("octant:crit-chance");

    private InMemoryDataService data;
    private List<LogRecord> logs;
    private Logger logger;
    private SimpleStatService service;

    @BeforeEach
    void setUp() {
        data = new InMemoryDataService();
        logs = new ArrayList<>();
        logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        service = new SimpleStatService(logger, data, 16);
    }

    private static StatContributor contributor(String source,
                                               BiConsumer<UUID, StatContributionSink> body) {
        return new StatContributor() {
            @Override
            public String source() {
                return source;
            }

            @Override
            public void contribute(UUID player, StatContributionSink sink) {
                body.accept(player, sink);
            }
        };
    }

    private boolean hasWarning(String fragment) {
        return logs.stream().anyMatch(record -> record.getLevel() == Level.WARNING
                && record.getMessage() != null && record.getMessage().contains(fragment));
    }

    // ── 计算 ──────────────────────────────────────────────────────────────────

    @Test
    void additiveModifiersApplyBeforePercentAndClampToDefinitionBounds() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        UUID player = UUID.randomUUID();
        StatContainer container = service.container(player);

        assertEquals(10.0, container.base(POWER));
        assertEquals(10.0, container.get(POWER));

        container.addModifier(StatModifier.flat(POWER, 10.0, "gear"));
        assertEquals(20.0, container.get(POWER), "基础 10 + 固定 10");

        container.addModifier(StatModifier.percent(POWER, 1.0, "buff"));
        assertEquals(40.0, container.get(POWER), "(10 + 10) × (1 + 1.0)");

        container.setBase(POWER, 95.0);
        assertEquals(100.0, container.get(POWER), "超过上限钳到 max");

        container.removeModifiers("buff");
        container.addModifier(StatModifier.flat(POWER, -200.0, "debuff"));
        assertEquals(0.0, container.get(POWER), "低于下限钳到 min");
    }

    @Test
    void unregisteredKeyFallsBackToDefaultUnboundedDefinition() {
        StatContainer container = service.container(UUID.randomUUID());

        assertEquals(0.0, container.base(POWER));
        assertEquals(0.0, container.get(POWER));

        container.setBase(POWER, 7.0);
        container.addModifier(StatModifier.flat(POWER, 3.0, "gear"));
        assertEquals(10.0, container.get(POWER));

        container.setBase(POWER, 1.0e308);
        container.addModifier(StatModifier.flat(POWER, 1.0e308, "huge"));
        assertEquals(Double.MAX_VALUE, container.get(POWER), "子项溢出到 +∞ 时取定义上限");
    }

    @Test
    void nonFiniteIntermediateResultsMapToBounds() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        StatContainer container = service.container(UUID.randomUUID());

        container.setBase(POWER, 1.0e308);
        container.addModifier(StatModifier.flat(POWER, 1.0e308, "huge"));
        assertEquals(100.0, container.get(POWER), "base + flat 溢出 → max");

        container.removeModifiers("huge");
        container.setBase(POWER, -1.0e308);
        container.addModifier(StatModifier.flat(POWER, -1.0e308, "huge"));
        assertEquals(0.0, container.get(POWER), "负向溢出 → min");

        // 0 × ∞ = NaN → 取下限
        container.setBase(POWER, 0.0);
        container.removeModifiers("huge");
        container.addModifier(StatModifier.percent(POWER, 1.0e308, "a"));
        container.addModifier(StatModifier.percent(POWER, 1.0e308, "b"));
        assertEquals(0.0, container.get(POWER));
    }

    // ── 基础值与持久化 ────────────────────────────────────────────────────────

    @Test
    void setBaseRejectsNonFiniteValuesAndPersistsValidOnes() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        UUID player = UUID.randomUUID();
        StatContainer container = service.container(player);

        assertThrows(IllegalArgumentException.class, () -> container.setBase(POWER, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> container.setBase(POWER, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> container.setBase(POWER, Double.NEGATIVE_INFINITY));
        assertEquals(10.0, container.base(POWER), "非法写入不得改变状态");
        assertEquals(0, data.saves());

        container.setBase(POWER, 25.0);
        assertEquals("# octant stat state v1\nbase|octant:attack-power|25.0\n", data.raw(DOMAIN, player));
        assertEquals(1, data.saves());
        assertEquals(25.0, container.base(POWER));
        assertEquals(25.0, container.get(POWER));
    }

    @Test
    void invalidatePersistsAndReloadsOnlyBases() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        StatContainer container = service.container(first);
        assertSame(container, service.container(first), "同一玩家返回同一容器实例");
        container.setBase(POWER, 25.0);
        container.addModifier(StatModifier.flat(POWER, 5.0, "gear"));
        assertEquals(30.0, container.get(POWER));

        StatContainer other = service.container(second);
        assertEquals(10.0, other.base(POWER), "不同玩家互不影响");
        other.setBase(POWER, 80.0);
        assertEquals(2, service.cachedContainers());

        service.invalidate(first);
        assertEquals(1, service.cachedContainers());
        StatContainer reloaded = service.container(first);
        assertNotSame(container, reloaded);
        assertEquals(25.0, reloaded.base(POWER), "基础值从仓储恢复");
        assertEquals(25.0, reloaded.get(POWER));
        assertTrue(reloaded.modifiers(POWER).isEmpty(), "修饰符是运行期状态，不随持久化恢复");

        service.invalidate(UUID.randomUUID());
        assertEquals(2, service.cachedContainers(), "失效未知玩家是空操作");

        service.invalidateAll();
        assertEquals(0, service.cachedContainers());
        assertEquals(80.0, service.container(second).base(POWER));

        service.flush();
        assertEquals(1, data.flushes());

        assertThrows(IllegalArgumentException.class, () -> service.container(null));
        assertThrows(IllegalArgumentException.class, () -> new SimpleStatService(logger, data, 0));
    }

    @Test
    void lruEvictsLeastRecentlyUsedContainerAndPersistsIt() {
        service = new SimpleStatService(logger, data, 2);
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();

        StatContainer ca = service.container(a);
        StatContainer cb = service.container(b);
        cb.setBase(POWER, 55.0);
        assertEquals(2, service.cachedContainers());

        assertSame(ca, service.container(a), "再次取用 a 刷新访问顺序，b 变成最久未用");

        StatContainer cc = service.container(c);
        assertNotNull(cc);
        assertEquals(2, service.cachedContainers(), "超过上限时淘汰最久未用的容器");

        StatContainer reloadedB = service.container(b);
        assertNotSame(cb, reloadedB, "b 已被淘汰，重新加载得到新实例");
        assertEquals(55.0, reloadedB.base(POWER), "淘汰前已把基础值写回仓储");

        assertNotSame(ca, service.container(a), "a 随后被淘汰");
        assertEquals(2, service.cachedContainers());
    }

    @Test
    void corruptPersistedStateFallsBackToEmptyWithWarning() {
        UUID player = UUID.randomUUID();
        data.putRaw(DOMAIN, player, "this is not a stat state\n");

        StatContainer container = service.container(player);
        assertEquals(0.0, container.base(POWER));
        assertEquals(0.0, container.get(POWER));
        assertTrue(hasWarning("Cannot load stat state"), "坏数据必须留下 WARNING 日志");
    }

    // ── 修饰符管理 ────────────────────────────────────────────────────────────

    @Test
    void sameSlotModifierReplacesInsteadOfStacking() {
        service.registerKey(StatDefinition.of(POWER, 0.0, -1000.0, 1000.0));
        StatContainer container = service.container(UUID.randomUUID());

        container.addModifier(StatModifier.flat(POWER, 5.0, "gear:sword"));
        container.addModifier(StatModifier.flat(POWER, 7.0, "gear:sword"));
        assertEquals(7.0, container.get(POWER));
        assertEquals(1, container.modifiers(POWER).size());

        container.addModifier(StatModifier.percent(POWER, 0.5, "gear:sword"));
        assertEquals(2, container.modifiers(POWER).size(), "同来源不同运算类型是两个槽位");
        assertEquals(10.5, container.get(POWER), "7 × 1.5");

        container.addModifier(new StatModifier(POWER, StatOperation.ADD, 1.0, "buff", -5));
        container.addModifier(new StatModifier(POWER, StatOperation.ADD, 2.0, "buff", 10));
        List<StatModifier> sorted = container.modifiers(POWER);
        assertEquals(List.of(-5, 0, 0, 10), sorted.stream().map(StatModifier::priority).toList());
        assertEquals("buff", sorted.get(0).source());
        assertEquals("buff", sorted.get(3).source());
        assertEquals(15.0, container.get(POWER), "(7 + 1 + 2) × 1.5");
        assertThrows(UnsupportedOperationException.class, () -> sorted.add(sorted.get(0)));
    }

    @Test
    void removeModifierMatchesExactlyAndRemoveModifiersNormalisesSource() {
        service.registerKey(StatDefinition.of(POWER, 0.0, -1000.0, 1000.0));
        service.registerKey(StatKey.parse("octant:crit-chance"));
        StatContainer container = service.container(UUID.randomUUID());

        container.addModifier(StatModifier.flat(POWER, 5.0, "Gear"));
        container.addModifier(StatModifier.percent(POWER, 0.2, "Gear"));
        container.addModifier(StatModifier.flat(CRIT, 0.1, "gear"));
        container.addModifier(StatModifier.flat(POWER, 1.0, "buff"));
        assertEquals(3, container.modifiers(POWER).size());
        assertEquals(1, container.modifiers(CRIT).size());
        assertEquals(7.2, container.get(POWER), 1.0e-9, "(5 + 1) × 1.2");

        assertEquals(3, container.removeModifiers("  GEAR "), "来源按 trim + 小写归一匹配");
        assertEquals(1, container.modifiers(POWER).size());
        assertTrue(container.modifiers(CRIT).isEmpty());
        assertEquals(1.0, container.get(POWER));
        assertEquals(0.0, container.get(CRIT));
        assertEquals(0, container.removeModifiers("gear"));
        assertEquals(0, container.removeModifiers(null));
        assertEquals(0, container.removeModifiers("   "));

        StatModifier buff = StatModifier.flat(POWER, 1.0, "buff");
        assertTrue(container.removeModifier(buff));
        assertFalse(container.removeModifier(buff), "重复移除返回 false");
        assertEquals(0.0, container.get(POWER));
    }

    @Test
    void keysAndSnapshotIncludeServiceBasesAndModifiers() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        service.registerKey(CRIT);
        StatKey weight = StatKey.parse("custom:weight");
        StatKey haste = StatKey.parse("buff:haste");
        StatContainer container = service.container(UUID.randomUUID());

        container.setBase(weight, 3.0);
        container.addModifier(new StatModifier(haste, StatOperation.PERCENT, 0.2, "buff", 0));

        Set<StatKey> keys = container.keys();
        assertEquals(4, keys.size());
        assertTrue(keys.containsAll(Set.of(POWER, CRIT, weight, haste)));
        assertThrows(UnsupportedOperationException.class, () -> keys.add(POWER));

        Map<StatKey, Double> snapshot = container.snapshot();
        assertEquals(10.0, snapshot.get(POWER));
        assertEquals(0.0, snapshot.get(CRIT));
        assertEquals(3.0, snapshot.get(weight));
        assertEquals(0.0, snapshot.get(haste), "未注册属性的修饰符按默认定义 base 0 计算");
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put(POWER, 1.0));
    }

    @Test
    void revisionTracksMutationsAndChangedKeysCanBeCleared() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        service.registerKey(CRIT);
        StatContainer container = service.container(UUID.randomUUID());

        assertEquals(0, container.revision());
        assertTrue(container.changedKeys().isEmpty());

        container.setBase(POWER, 20.0);
        assertEquals(1, container.revision());
        assertEquals(Set.of(POWER), container.changedKeys());
        assertThrows(UnsupportedOperationException.class, () -> container.changedKeys().add(CRIT));

        container.addModifier(StatModifier.flat(POWER, 5.0, "gear"));
        container.addModifier(StatModifier.flat(POWER, 6.0, "gear"));
        assertEquals(3, container.revision(), "同槽位替换也算一次变更");

        container.recalculate();
        assertEquals(3, container.revision(), "重算不清空脏标记也不推进版本");
        assertEquals(26.0, container.get(POWER), "基础 20 + 替换后的固定 6");

        container.clearChangedKeys();
        assertTrue(container.changedKeys().isEmpty());
        assertEquals(3, container.revision());

        container.setBase(CRIT, 1.0);
        assertEquals(4, container.revision());
        assertEquals(Set.of(CRIT), container.changedKeys());

        assertFalse(container.removeModifier(StatModifier.flat(CRIT, 99.0, "nobody")));
        assertEquals(4, container.revision(), "无效移除不得推进版本");
    }

    // ── 定义注册 / 覆盖 / 注销 ────────────────────────────────────────────────

    @Test
    void registerKeyStoresDefinitionAndOverridesRecomputeCachedContainers() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        assertEquals(Optional.of(StatDefinition.of(POWER, 10.0, 0.0, 100.0)), service.definition(POWER));
        assertEquals(Set.of(POWER), service.keys());
        assertThrows(UnsupportedOperationException.class, () -> service.keys().add(CRIT));

        StatContainer container = service.container(UUID.randomUUID());
        assertEquals(10.0, container.get(POWER));
        container.setBase(POWER, 20.0);
        container.clearChangedKeys();
        long revisionBefore = container.revision();

        service.registerKey(StatDefinition.of(POWER, 30.0, 0.0, 50.0));
        assertEquals(20.0, container.get(POWER), "基础值保留，上限变化不影响 20");
        assertEquals(revisionBefore + 1, container.revision());
        assertTrue(container.changedKeys().contains(POWER), "被覆盖的定义要让已缓存容器重算并标脏");

        service.registerKey(StatDefinition.of(POWER, 30.0, 0.0, 15.0));
        assertEquals(15.0, container.get(POWER), "新的上限立即作用于缓存值");
        assertEquals(20.0, container.base(POWER), "基础值本身不被定义改写");

        service.registerKey(CRIT);
        assertEquals(Optional.of(StatDefinition.of(CRIT)), service.definition(CRIT));
        assertEquals(2, service.keys().size());
    }

    @Test
    void unregisterKeyClearsBaseAndModifiersAndReRegisterDoesNotRestore() {
        StatDefinition original = StatDefinition.of(POWER, 10.0, 0.0, 100.0);
        service.registerKey(original);
        UUID player = UUID.randomUUID();
        StatContainer container = service.container(player);
        container.setBase(POWER, 42.0);
        container.addModifier(StatModifier.flat(POWER, 5.0, "gear"));
        assertEquals(47.0, container.get(POWER));
        container.clearChangedKeys();

        assertEquals(Optional.of(original), service.unregisterKey(POWER));
        assertEquals(Optional.empty(), service.definition(POWER));
        assertFalse(service.keys().contains(POWER));
        assertTrue(container.changedKeys().contains(POWER));
        assertTrue(container.modifiers(POWER).isEmpty(), "注销定义同时移除该键的全部修饰符");
        assertEquals(0.0, container.base(POWER), "基础值被清除，回退默认定义 0");
        assertEquals(0.0, container.get(POWER));
        assertEquals("# octant stat state v1\n", data.raw(DOMAIN, player), "清理后的基础值写回仓储");
        assertEquals(Optional.empty(), service.unregisterKey(POWER), "再次注销返回空");
        assertEquals(Optional.empty(), service.unregisterKey(StatKey.parse("never-registered")));

        service.registerKey(original);
        assertEquals(10.0, container.base(POWER), "重新注册不会恢复旧基础值");
        assertEquals(10.0, container.get(POWER));
    }

    // ── 属性贡献者 ────────────────────────────────────────────────────────────

    @Test
    void contributorAppliesToNewContainersAndExistingOnes() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        StatContributor gear = contributor("Gear", (player, sink) -> {
            sink.flat(POWER, 5.0);
            sink.percent(POWER, 0.1);
            sink.add(CRIT, StatOperation.ADD, 0.05);
        });
        service.registerContributor(gear);

        UUID player = UUID.randomUUID();
        StatContainer container = service.container(player);
        assertEquals(16.5, container.get(POWER), 1.0e-9);
        assertEquals(0.05, container.get(CRIT), 1.0e-9);
        assertEquals(2, container.modifiers(POWER).size());
        assertEquals("gear", container.modifiers(POWER).get(0).source(), "来源归一为小写");

        service.registerContributor(contributor("buff", (p, sink) -> sink.flat(POWER, 4.0)));
        assertEquals(20.9, container.get(POWER), 1.0e-9, "注册后立即作用于已缓存容器");
        assertEquals(1, container.modifiers(POWER).stream().filter(m -> m.source().equals("buff")).count());
    }

    @Test
    void replacingContributorReplacesOnlyThatSource() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        service.registerContributor(contributor("gear", (p, sink) -> {
            sink.flat(POWER, 5.0);
            sink.percent(POWER, 0.1);
        }));
        service.registerContributor(contributor("buff", (p, sink) -> sink.flat(POWER, 1.0)));
        StatContainer container = service.container(UUID.randomUUID());
        assertEquals((10.0 + 5.0 + 1.0) * 1.1, container.get(POWER), 1.0e-9);

        service.registerContributor(contributor("GEAR", (p, sink) -> sink.flat(POWER, 3.0)));
        assertEquals(10.0 + 3.0 + 1.0, container.get(POWER), 1.0e-9, "旧 gear 贡献被整体替换");
        assertEquals(1, container.modifiers(POWER).stream().filter(m -> m.source().equals("gear")).count());
        assertEquals(1, container.modifiers(POWER).stream().filter(m -> m.source().equals("buff")).count());
    }

    @Test
    void unregisterContributorRemovesItsModifiers() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        service.registerContributor(contributor("gear", (p, sink) -> sink.flat(POWER, 5.0)));
        StatContainer container = service.container(UUID.randomUUID());
        assertEquals(15.0, container.get(POWER));

        service.unregisterContributor(" Gear ");
        assertEquals(10.0, container.get(POWER));
        assertTrue(container.modifiers(POWER).isEmpty());

        service.unregisterContributor(null);
        service.unregisterContributor("never-registered");
        assertEquals(10.0, container.get(POWER));
    }

    @Test
    void refreshContributorsReplaysWithoutStacking() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        int[] bonus = {5};
        service.registerContributor(contributor("dynamic", (p, sink) -> sink.flat(POWER, bonus[0])));
        UUID player = UUID.randomUUID();
        StatContainer container = service.container(player);
        assertEquals(15.0, container.get(POWER));

        bonus[0] = 8;
        service.refreshContributors(player);
        assertEquals(18.0, container.get(POWER));
        assertEquals(1, container.modifiers(POWER).size(), "刷新先清后放，不会叠加");

        service.refreshContributors(UUID.randomUUID());
        assertEquals(18.0, container.get(POWER), "未知玩家刷新是空操作");
    }

    @Test
    void throwingContributorIsLoggedAndSkippedWithoutPartialBonus() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        service.registerContributor(contributor("evil", (p, sink) -> {
            sink.flat(POWER, 5.0);
            throw new IllegalStateException("boom");
        }));
        service.registerContributor(contributor("ok", (p, sink) -> sink.flat(POWER, 2.0)));

        StatContainer container = service.container(UUID.randomUUID());
        assertEquals(12.0, container.get(POWER), "evil 先加的 5 点不能留下半套加成");
        assertEquals(1, container.modifiers(POWER).size());
        assertEquals("ok", container.modifiers(POWER).get(0).source());
        assertTrue(hasWarning("evil"), "失败贡献者要记录 WARNING");
        assertTrue(hasWarning("skipped"));
        assertTrue(logs.stream().anyMatch(record -> record.getThrown() instanceof IllegalStateException));
    }

    @Test
    void contributorArgumentValidationAndNonFiniteContribution() {
        service.registerKey(StatDefinition.of(POWER, 10.0, 0.0, 100.0));
        assertThrows(NullPointerException.class, () -> service.registerContributor(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.registerContributor(contributor("Bad Source!", (p, sink) -> sink.flat(POWER, 1.0))));
        assertThrows(IllegalArgumentException.class,
                () -> service.registerContributor(contributor("", (p, sink) -> sink.flat(POWER, 1.0))));
        assertThrows(IllegalArgumentException.class, () -> service.refreshContributors(null));

        service.registerContributor(contributor("nan", (p, sink) -> sink.add(POWER, StatOperation.ADD, Double.NaN)));
        StatContainer container = service.container(UUID.randomUUID());
        assertEquals(10.0, container.get(POWER));
        assertTrue(container.modifiers(POWER).isEmpty());
        assertTrue(hasWarning("nan"));
    }

    @Test
    void statServiceInterfaceTypeIsSatisfied() {
        StatService api = service;
        api.registerKey(POWER);
        assertEquals(Optional.of(StatDefinition.of(POWER)), api.definition(POWER));
        StatContainer container = api.container(UUID.randomUUID());
        container.setBase(POWER, 3.0);
        assertEquals(3.0, container.get(POWER));
        api.invalidateAll();
        assertEquals(0, service.cachedContainers());
    }
}
