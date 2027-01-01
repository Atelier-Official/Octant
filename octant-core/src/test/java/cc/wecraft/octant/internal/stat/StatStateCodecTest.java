package cc.wecraft.octant.internal.stat;

import cc.wecraft.octant.api.data.DataException;
import cc.wecraft.octant.api.stat.StatKey;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link StatState} 与 {@link StatStateCodec} 的编码、解码与坏数据防御。
 */
class StatStateCodecTest {

    private final StatStateCodec codec = new StatStateCodec();

    @Test
    void emptyStateEncodesToHeaderOnly() {
        assertEquals("# octant stat state v1\n", codec.encode(StatState.EMPTY));
        assertTrue(codec.decode("# octant stat state v1\n").bases().isEmpty());
        assertTrue(codec.decode("").bases().isEmpty());
    }

    @Test
    void encodeSortsKeysAndWritesBaseLines() {
        Map<StatKey, Double> bases = new LinkedHashMap<>();
        bases.put(StatKey.parse("veyra:mana"), 120.0);
        bases.put(StatKey.parse("octant:attack-power"), 25.0);
        bases.put(StatKey.parse("octant:crit"), 0.15);

        String payload = codec.encode(new StatState(bases));
        assertEquals("""
                # octant stat state v1
                base|octant:attack-power|25.0
                base|octant:crit|0.15
                base|veyra:mana|120.0
                """, payload);
    }

    @Test
    void encodeIsStableRegardlessOfInsertionOrder() {
        StatKey a = StatKey.parse("octant:a");
        StatKey b = StatKey.parse("octant:b");
        Map<StatKey, Double> first = new LinkedHashMap<>();
        first.put(b, 2.0);
        first.put(a, 1.0);
        Map<StatKey, Double> second = new LinkedHashMap<>();
        second.put(a, 1.0);
        second.put(b, 2.0);
        assertEquals(codec.encode(new StatState(first)), codec.encode(new StatState(second)));
    }

    @Test
    void decodeRoundTripsEncodedState() {
        Map<StatKey, Double> bases = new LinkedHashMap<>();
        bases.put(StatKey.parse("octant:attack-power"), 25.5);
        bases.put(StatKey.parse("veyra:mana"), -3.25);
        StatState original = new StatState(bases);

        StatState decoded = codec.decode(codec.encode(original));
        assertEquals(original, decoded);
        assertEquals(25.5, decoded.bases().get(StatKey.parse("attack-power")));
        assertEquals(-3.25, decoded.bases().get(StatKey.parse("veyra:mana")));
    }

    @Test
    void decodeIgnoresBlankLinesCommentsAndSurroundingWhitespace() {
        String payload = "# octant stat state v1\n"
                + "\n"
                + "   \t\n"
                + "   # 手写注释\n"
                + "  base|octant:attack-power|25.0  \n"
                + "\tbase|octant:crit|0.15\t\n";
        StatState state = codec.decode(payload);
        assertEquals(2, state.bases().size());
        assertEquals(25.0, state.bases().get(StatKey.parse("octant:attack-power")));
        assertEquals(0.15, state.bases().get(StatKey.parse("octant:crit")));
    }

    @Test
    void decodeKeepsLastValueForDuplicateKeys() {
        StatState state = codec.decode("base|octant:x|1.0\nbase|octant:x|2.0\n");
        assertEquals(1, state.bases().size());
        assertEquals(2.0, state.bases().get(StatKey.parse("x")));
    }

    @Test
    void decodeRejectsBadLinesWithDataException() {
        String[] badPayloads = {
                "garbage",
                "base|octant:x",
                "base|octant:x|1.0|extra",
                "foo|octant:x|1.0",
                "base||1.0",
                "base|NOT A KEY|1.0",
                "base|octant:x|abc",
                "base|octant:x|NaN",
                "base|octant:x|Infinity",
                "base|octant:x|-Infinity",
                "# octant stat state v1\nbase|octant:ok|1.0\nbroken line\n",
        };
        for (String payload : badPayloads) {
            assertThrows(DataException.class, () -> codec.decode(payload), payload);
        }
    }

    @Test
    void badLineExceptionCarriesOffendingLine() {
        DataException error = assertThrows(DataException.class,
                () -> codec.decode("base|octant:x|oops"));
        assertTrue(error.getMessage().contains("base|octant:x|oops"), error.getMessage());
    }

    @Test
    void stateRejectsInvalidEntriesAndIsImmutable() {
        StatKey key = StatKey.parse("x");
        assertThrows(IllegalArgumentException.class, () -> new StatState(Map.of(key, Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> new StatState(Map.of(key, Double.POSITIVE_INFINITY)));
        assertThrows(NullPointerException.class, () -> new StatState(Map.of(key, null)));

        StatState state = new StatState(Map.of(key, 1.0));
        assertThrows(UnsupportedOperationException.class, () -> state.bases().put(key, 2.0));
        assertEquals(StatState.EMPTY, new StatState(Map.of()));
        assertTrue(StatState.EMPTY.bases().isEmpty());
    }
}
