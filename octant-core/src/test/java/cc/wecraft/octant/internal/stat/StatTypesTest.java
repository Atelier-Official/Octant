package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.stat.StatDefinition;
import cc.wecraft.octant.api.stat.StatKey;
import cc.wecraft.octant.api.stat.StatModifier;
import cc.wecraft.octant.api.stat.StatOperation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 属性值对象的纯 JVM 校验：{@link StatKey}、{@link StatModifier}、{@link StatDefinition}。
 */
class StatTypesTest {

    // ── StatKey ──────────────────────────────────────────────────────────────

    @Test
    void parseAppliesDefaultNamespaceAndLowercases() {
        StatKey bare = StatKey.parse("attack-power");
        assertEquals("octant", bare.namespace());
        assertEquals("attack-power", bare.id());
        assertEquals("octant:attack-power", bare.key());

        StatKey qualified = StatKey.parse("Veyra:Mana_Regen");
        assertEquals("veyra", qualified.namespace());
        assertEquals("mana_regen", qualified.id());
        assertEquals("veyra:mana_regen", qualified.key());

        StatKey padded = StatKey.parse("  octant:x  ");
        assertEquals("octant:x", padded.key());
        assertEquals(StatKey.parse("x"), StatKey.parse("octant:x"));
        assertEquals(StatKey.parse("x").hashCode(), StatKey.parse("octant:x").hashCode());
        assertEquals(StatKey.of("octant", "x"), StatKey.parse("x"));
    }

    @Test
    void parseRejectsMalformedKeys() {
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse(null));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse(""));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse(":x"));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("octant:"));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("octant: "));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("octant:a:b"));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("octant:攻击力"));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("octant:a b"));
        assertThrows(IllegalArgumentException.class, () -> StatKey.parse("ns/a:x"));
    }

    @Test
    void constructorEnforcesPatternAndLengthLimits() {
        assertEquals(64, new StatKey("a".repeat(64), "x").namespace().length());
        assertThrows(IllegalArgumentException.class, () -> new StatKey("a".repeat(65), "x"));

        assertEquals(128, new StatKey("octant", "b".repeat(128)).id().length());
        assertThrows(IllegalArgumentException.class, () -> new StatKey("octant", "b".repeat(129)));

        assertEquals("ns.1_2-3:ok.id_9", new StatKey("ns.1_2-3", "OK.id_9").key());
        assertThrows(IllegalArgumentException.class, () -> new StatKey(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> new StatKey("octant", null));
        assertThrows(IllegalArgumentException.class, () -> new StatKey("UPPER!", "x"));
    }

    // ── StatModifier ─────────────────────────────────────────────────────────

    @Test
    void modifierFactoriesAndSourceNormalisation() {
        StatKey key = StatKey.parse("attack-power");

        StatModifier flat = StatModifier.flat(key, 5.0, "  Gear:Sword ");
        assertEquals(StatOperation.ADD, flat.operation());
        assertEquals("gear:sword", flat.source());
        assertEquals(0, flat.priority());
        assertEquals("octant:attack-power|gear:sword|ADD|0", flat.identity());

        StatModifier percent = StatModifier.percent(key, 0.25, "buff");
        assertEquals(StatOperation.PERCENT, percent.operation());
        assertEquals("octant:attack-power|buff|PERCENT|0", percent.identity());
        assertNotEquals(flat.identity(), percent.identity());

        assertEquals("a.b_c-d:e", new StatModifier(key, StatOperation.ADD, 1, "A.B_C-D:E", 3).source());
    }

    @Test
    void modifierRejectsInvalidValues() {
        StatKey key = StatKey.parse("x");
        assertThrows(IllegalArgumentException.class,
                () -> new StatModifier(key, StatOperation.ADD, Double.NaN, "s", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new StatModifier(key, StatOperation.ADD, Double.POSITIVE_INFINITY, "s", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new StatModifier(key, StatOperation.ADD, 1.0, "bad source", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new StatModifier(key, StatOperation.ADD, 1.0, "", 0));
        assertThrows(IllegalArgumentException.class,
                () -> new StatModifier(key, StatOperation.ADD, 1.0, null, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new StatModifier(key, StatOperation.ADD, 1.0, "s".repeat(97), 0));
        assertThrows(NullPointerException.class,
                () -> new StatModifier(null, StatOperation.ADD, 1.0, "s", 0));
        assertThrows(NullPointerException.class,
                () -> new StatModifier(key, null, 1.0, "s", 0));

        assertEquals(96, new StatModifier(key, StatOperation.ADD, 1.0, "s".repeat(96), 0).source().length());
    }

    @Test
    void sameSlotComparesIdentityFieldsOnly() {
        StatKey key = StatKey.parse("x");
        StatModifier first = new StatModifier(key, StatOperation.ADD, 5.0, "gear", 1);
        StatModifier sameIdentityDifferentValue = new StatModifier(key, StatOperation.ADD, 9.0, "gear", 1);

        assertTrue(first.sameSlot(sameIdentityDifferentValue));
        assertTrue(first.sameSlot(first));
        assertFalse(first.sameSlot(null));
        assertFalse(first.sameSlot(new StatModifier(key, StatOperation.PERCENT, 5.0, "gear", 1)));
        assertFalse(first.sameSlot(new StatModifier(key, StatOperation.ADD, 5.0, "gear", 2)));
        assertFalse(first.sameSlot(new StatModifier(key, StatOperation.ADD, 5.0, "buff", 1)));
        assertFalse(first.sameSlot(new StatModifier(StatKey.parse("y"), StatOperation.ADD, 5.0, "gear", 1)));
        assertFalse(first.equals(sameIdentityDifferentValue));
    }

    // ── StatDefinition ───────────────────────────────────────────────────────

    @Test
    void definitionDefaultsAndClamping() {
        StatKey key = StatKey.parse("x");

        StatDefinition unbounded = StatDefinition.of(key);
        assertEquals(0.0D, unbounded.base());
        assertEquals(-Double.MAX_VALUE, unbounded.min());
        assertEquals(Double.MAX_VALUE, unbounded.max());

        StatDefinition clampedHigh = StatDefinition.of(key, 150.0, 0.0, 100.0);
        assertEquals(100.0D, clampedHigh.base());
        assertEquals(0.0D, clampedHigh.min());
        assertEquals(100.0D, clampedHigh.max());

        StatDefinition clampedLow = StatDefinition.of(key, -5.0, 0.0, 100.0);
        assertEquals(0.0D, clampedLow.base());

        StatDefinition inside = StatDefinition.of(key, 42.0, 0.0, 100.0);
        assertEquals(42.0D, inside.base());
        assertEquals(StatDefinition.of(key, 42.0, 0.0, 100.0), inside);
    }

    @Test
    void definitionRejectsInvalidBoundsAndNonFiniteNumbers() {
        StatKey key = StatKey.parse("x");
        assertThrows(IllegalArgumentException.class, () -> StatDefinition.of(key, 5.0, 10.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> StatDefinition.of(key, Double.NaN, 0.0, 100.0));
        assertThrows(IllegalArgumentException.class, () -> StatDefinition.of(key, 0.0, Double.NEGATIVE_INFINITY, 100.0));
        assertThrows(IllegalArgumentException.class, () -> StatDefinition.of(key, 0.0, 0.0, Double.POSITIVE_INFINITY));
        assertThrows(NullPointerException.class, () -> StatDefinition.of(null));

        // 等值边界合法
        assertEquals(5.0D, StatDefinition.of(key, 5.0, 5.0, 5.0).base());
    }
}
