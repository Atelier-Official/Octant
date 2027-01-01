package cc.wecraft.octant.bench;

import cc.wecraft.octant.internal.stat.StatCodecBenchSupport;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 基准基础设施单测：统计口径（中位数/p95/标准差）、JSON 序列化转义与
 * 固定夹具语义（23 阶段文档、属性编解码快照）。全部为可手算验证的精确断言。
 */
class BenchCoreTest {

    // ---------------------------------------------------------------- 统计

    @Test
    void statisticsUseNearestRankP95AndExactMedianForOddSamples() {
        double[] samples = {5.0, 1.0, 4.0, 2.0, 3.0};
        BenchStatistics stats = BenchStatistics.of(samples);
        assertEquals(1.0, stats.min(), 0.0);
        assertEquals(3.0, stats.median(), 0.0);
        assertEquals(3.0, stats.mean(), 0.0);
        assertEquals(5.0, stats.p95(), 0.0);
        assertEquals(5.0, stats.max(), 0.0);
        assertEquals(Math.sqrt(2.0), stats.stddev(), 1.0e-12);
    }

    @Test
    void statisticsAverageMiddlePairForEvenSamplesAndSortUnsortedInput() {
        double[] samples = {40.0, 10.0, 30.0, 20.0};
        BenchStatistics stats = BenchStatistics.of(samples);
        assertEquals(10.0, stats.min(), 0.0);
        assertEquals(25.0, stats.median(), 0.0);
        assertEquals(25.0, stats.mean(), 0.0);
        // 最近秩法：ceil(0.95*4)=4 → 第 4 个排序样本 40。
        assertEquals(40.0, stats.p95(), 0.0);
        assertEquals(40.0, stats.max(), 0.0);
        assertEquals(Math.sqrt(125.0), stats.stddev(), 1.0e-12);
        assertEquals(40.0, samples[0], 0.0, "统计不得原地修改输入数组");
    }

    @Test
    void statisticsP95IndexForManySamplesIsNearestRank() {
        double[] samples = new double[20];
        for (int index = 0; index < samples.length; index++) {
            samples[index] = index + 1.0;
        }
        BenchStatistics stats = BenchStatistics.of(samples);
        assertEquals(19.0, stats.p95(), 0.0, "ceil(0.95*20)=19 → 第 19 个样本");
        assertEquals(10.5, stats.median(), 0.0);
    }

    @Test
    void statisticsRejectEmptyAndNonPositiveOrNonFiniteSamples() {
        assertThrows(IllegalArgumentException.class, () -> BenchStatistics.of(null));
        assertThrows(IllegalArgumentException.class, () -> BenchStatistics.of(new double[0]));
        assertThrows(IllegalArgumentException.class, () -> BenchStatistics.of(new double[]{1.0, 0.0}));
        assertThrows(IllegalArgumentException.class, () -> BenchStatistics.of(new double[]{1.0, -1.0}));
        assertThrows(IllegalArgumentException.class, () -> BenchStatistics.of(new double[]{Double.NaN}));
        assertThrows(IllegalArgumentException.class,
                () -> BenchStatistics.of(new double[]{Double.POSITIVE_INFINITY}));
    }

    // ---------------------------------------------------------------- JSON

    @Test
    void jsonEscapesQuotesBackslashesControlsAndKeepsUnicode() {
        String raw = "引号\" 反斜杠\\ 换行\n 制表\t 控制\u0001 结束";
        assertEquals("\"引号\\\" 反斜杠\\\\ 换行\\n 制表\\t 控制\\u0001 结束\"", BenchJson.escape(raw));
    }

    @Test
    void jsonWritesNestedStructuresWithFixedOrderAndRoundedNumbers() {
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("z", List.of(1, 2L, 3.14159D));
        object.put("a", Map.of("flag", true));
        object.put("emptyList", List.of());
        object.put("emptyMap", Map.of());
        object.put("nil", null);
        String json = BenchJson.write(object);
        assertEquals("""
                {
                  "z": [
                    1,
                    2,
                    3.142
                  ],
                  "a": {
                    "flag": true
                  },
                  "emptyList": [],
                  "emptyMap": {},
                  "nil": null
                }
                """, json);
    }

    @Test
    void jsonRoundsSmallNumbersToZeroAndRejectsNonFinite() {
        assertEquals("0\n", BenchJson.write(0.0));
        assertEquals("0\n", BenchJson.write(-0.00001D));
        assertEquals("-0.125\n", BenchJson.write(-0.125D));
        assertEquals("123456789012345\n", BenchJson.write(123456789012345L));
        assertThrows(IllegalArgumentException.class, () -> BenchJson.write(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> BenchJson.write(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> BenchJson.write(new Object()));
        assertThrows(IllegalArgumentException.class, () -> BenchJson.write(Map.of(1, "non-string-key")));
    }

    // ---------------------------------------------------------------- 夹具

    @Test
    void twentyThreeStageFixtureCoversEveryBuiltinTypeWithExactCounts() {
        Map<String, Object> document = BenchFixtures.twentyThreeRootStageDocument();
        @SuppressWarnings("unchecked")
        List<Object> pipeline = (List<Object>) document.get("pipeline");
        assertEquals(23, pipeline.size());
        List<String> types = new ArrayList<>();
        for (Object stage : pipeline) {
            @SuppressWarnings("unchecked")
            Map<String, Object> wrapper = (Map<String, Object>) stage;
            assertEquals(1, wrapper.size(), "每个根阶段只能有一个阶段类型键");
            types.add(wrapper.keySet().iterator().next());
        }
        assertEquals(23, types.stream().distinct().count(), "根阶段类型必须互不重复且覆盖 23 种内置阶段");
        assertTrue(types.containsAll(List.of("require", "condition", "set-var", "repeat", "probability")));
        // 三个容器阶段的嵌套子阶段总数 1 + 1 + 2 = 4，因此含嵌套为 27。
        @SuppressWarnings("unchecked")
        Map<String, Object> condition = (Map<String, Object>) ((Map<String, Object>) pipeline.get(22)).get("condition");
        assertEquals(1, ((List<?>) condition.get("then")).size());
        assertEquals(1, ((List<?>) condition.get("else")).size());
    }

    @Test
    void statCodecFixtureIsStableEightKeySortedPayload() {
        assertEquals(8, StatCodecBenchSupport.keys());
        assertEquals(233, StatCodecBenchSupport.payloadLength());
        String payload = StatCodecBenchSupport.payload();
        assertTrue(payload.startsWith("# octant stat state v1\n"));
        String[] lines = payload.split("\n");
        assertEquals(9, lines.length, "1 行文件头 + 8 行 base");
        List<String> keys = new ArrayList<>();
        for (int index = 1; index < lines.length; index++) {
            assertTrue(lines[index].startsWith("base|"), lines[index]);
            String[] parts = lines[index].split("\\|");
            assertEquals(3, parts.length);
            keys.add(parts[1]);
        }
        List<String> sorted = new ArrayList<>(keys);
        sorted.sort(String::compareTo);
        assertEquals(sorted, keys, "codec 必须按属性键字典序输出");
        assertEquals(8, keys.stream().distinct().count());
        assertEquals(StatCodecBenchSupport.payloadLength() * 31L + 8,
                StatCodecBenchSupport.roundTrip());
        assertFalse(payload.contains("NaN"));
    }
}
