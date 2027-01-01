package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.animation.AnimationException;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.ParticleParameter;
import cc.wecraft.octant.api.animation.ParticleParameterKind;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticlePresetService;
import cc.wecraft.octant.api.animation.ParticleShape;
import cc.wecraft.octant.api.animation.ResolvedParticlePreset;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 粒子预设库 v1：内置表、别名归一、参数覆盖、错误码与 schema 边界。
 */
class ParticlePresetServiceTest {

    private static ParticlePresetService defaultService() {
        ParticlePreset frost = ParticlePresetDefaults.build("octant:frost-ring", ParticleShape.RING, Map.of(
                "particle", "snowflake", "count", 20, "radius", 1.2D, "y-offset", 0.0D, "speed", 0.0D));
        return new SimpleParticlePresetService(AnimationLimits.defaults(), List.of(frost));
    }

    private static void assertCode(String expected, ParticlePresetService service, String id, Map<String, ?> overrides) {
        AnimationException error = assertThrows(AnimationException.class,
                () -> service.resolve(id, overrides));
        assertEquals(expected, error.code(), error.format());
    }

    @Test
    void bundledPresetsCoverAllShapesAndSortIds() {
        ParticlePresetService service = defaultService();
        assertEquals(List.of(
                "octant:arcane-sphere",
                "octant:ember-spiral",
                "octant:flame-burst",
                "octant:flame-ring",
                "octant:frost-ring",
                "octant:soul-helix"), List.copyOf(service.ids()));
    }

    @Test
    void lookupNormalizesAliasCaseAndNamespace() {
        ParticlePresetService service = defaultService();
        assertEquals("octant:flame-ring", service.find("flame-ring").orElseThrow().id());
        assertEquals("octant:flame-ring", service.find(" OCTANT:FLAME-RING ").orElseThrow().id());
        assertTrue(service.find("missing").isEmpty());
        assertTrue(service.find("bad id!").isEmpty());
        assertTrue(service.find("").isEmpty());
        assertTrue(service.find(null).isEmpty());
    }

    @Test
    void resolveUsesDocumentedDefaultsAndSupportsOverrides() {
        ParticlePresetService service = defaultService();
        ResolvedParticlePreset ring = service.resolve("flame-ring");
        assertEquals("octant:flame-ring", ring.presetId());
        assertEquals(ParticleShape.RING, ring.shape());
        assertEquals("flame", ring.particle());
        assertEquals(24, ring.count());
        assertEquals(1.5D, ring.radius(), 0.0D);
        assertEquals(0.0D, ring.yOffset(), 0.0D);
        assertEquals(0.01D, ring.speed(), 0.0D);
        assertEquals(0.0D, ring.height(), 0.0D);
        assertEquals(0.0D, ring.turns(), 0.0D);
        assertEquals(List.of("count", "radius", "y-offset", "speed"), List.copyOf(ring.numbers().keySet()));

        ResolvedParticlePreset helix = service.resolve("ember-spiral", Map.of(
                "count", 120, "radius", 5.0D, "particle", "soul_fire_flame"));
        assertEquals("octant:ember-spiral", helix.presetId());
        assertEquals(ParticleShape.HELIX, helix.shape());
        assertEquals("soul_fire_flame", helix.particle());
        assertEquals(120, helix.count());
        assertEquals(5.0D, helix.radius(), 0.0D);
        assertEquals(2.4D, helix.height(), 0.0D);
        assertEquals(2.0D, helix.turns(), 0.0D);

        ResolvedParticlePreset fromText = service.resolve("flame-burst", Map.of("count", " 48 ", "radius", "0.5"));
        assertEquals(48, fromText.count());
        assertEquals(0.5D, fromText.radius(), 0.0D);
        assertEquals(ParticleShape.POINT, fromText.shape());
        assertEquals("flame", fromText.particle());
        assertEquals(0.05D, fromText.speed(), 0.0D);
    }

    @Test
    void unknownPresetAndUnknownParameterUseDistinctCodes() {
        ParticlePresetService service = defaultService();
        assertCode("PRESET_UNKNOWN", service, "missing", Map.of());
        assertCode("PRESET_UNKNOWN", service, null, Map.of());
        assertCode("PRESET_UNKNOWN", service, "bad id!", Map.of());
        assertCode("PRESET_PARAMETER_UNKNOWN", service, "flame-ring", Map.of("foo", 1));
        assertCode("PRESET_PARAMETER_UNKNOWN", service, "flame-ring", Map.of("turns", 2.0D));
        assertCode("PRESET_PARAMETER_UNKNOWN", service, "flame-burst", Map.of("y-offset", 1.0D));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of(" ", 1));
    }

    @Test
    void invalidParameterValuesAreRejected() {
        ParticlePresetService service = defaultService();
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("count", 0));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("count", 513));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("count", 12.5D));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("count", "abc"));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("count", Boolean.FALSE));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("radius", -0.1D));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("radius", 17.0D));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("speed", 1.1D));
        assertCode("PRESET_PARAMETER_INVALID", service, "ember-spiral", Map.of("turns", 0.1D));
        assertCode("PRESET_PARAMETER_INVALID", service, "ember-spiral", Map.of("height", 20.0D));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("particle", "Bad Key"));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("particle", ""));
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", Map.of("particle", 42));
        Map<String, Object> nullValue = new HashMap<>();
        nullValue.put("count", null);
        assertCode("PRESET_PARAMETER_INVALID", service, "flame-ring", nullValue);
    }

    @Test
    void maxParticlesLimitIsEnforcedSeparatelyFromSchemaRange() {
        AnimationLimits defaults = AnimationLimits.defaults();
        SimpleParticlePresetService defaultService = new SimpleParticlePresetService(defaults);
        assertCode("PRESET_LIMIT", defaultService, "flame-ring", Map.of("count", 300));
        assertCode("PRESET_PARAMETER_INVALID", defaultService, "flame-ring", Map.of("count", 513));

        AnimationLimits limits = new AnimationLimits(8, 64, 1200L, 64, 16);
        ParticlePresetService service = new SimpleParticlePresetService(limits);
        assertCode("PRESET_LIMIT", service, "flame-ring", Map.of());
        assertCode("PRESET_LIMIT", service, "ember-spiral", Map.of("count", 20));
        ResolvedParticlePreset ok = service.resolve("ember-spiral", Map.of("count", 16));
        assertEquals(16, ok.count());
        assertEquals(16, service.resolve("flame-ring", Map.of("count", 16)).count());
    }

    @Test
    void presetBuilderRejectsInvalidShapesValuesAndKeys() {
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.build("octant:bad", ParticleShape.POINT, Map.of("turns", 2.0D)));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.build("octant:bad", ParticleShape.RING, Map.of("count", 0)));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.build("octant:bad", ParticleShape.RING, Map.of("count", 1.5D)));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.build("octant:bad", ParticleShape.RING, Map.of("radius", "abc")));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.build("octant:bad", ParticleShape.RING, Map.of("particle", "Not Key")));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.build("bad id", ParticleShape.RING, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.parseNumber("count", Boolean.TRUE));
        assertThrows(IllegalArgumentException.class,
                () -> ParticlePresetDefaults.parseNumber("count", Double.NaN));
    }

    @Test
    void presetValueObjectRejectsDuplicatesAndMissingRequiredParameters() {
        ParticleParameter particle = new ParticleParameter("particle", ParticleParameterKind.PARTICLE, "flame", 0.0D, 0.0D);
        ParticleParameter count = new ParticleParameter("count", ParticleParameterKind.INTEGER, "12", 1.0D, 512.0D);
        ParticleParameter speed = new ParticleParameter("speed", ParticleParameterKind.NUMBER, "0.0", 0.0D, 1.0D);
        assertThrows(IllegalArgumentException.class,
                () -> new ParticlePreset("octant:bad", ParticleShape.POINT, List.of(particle, count)));
        assertThrows(IllegalArgumentException.class,
                () -> new ParticlePreset("octant:bad", ParticleShape.POINT, List.of(particle, count, speed, count)));
        assertThrows(IllegalArgumentException.class,
                () -> new ParticlePreset("bad", ParticleShape.POINT, List.of(particle, count, speed)));
        assertThrows(IllegalArgumentException.class,
                () -> new ParticleParameter("Bad", ParticleParameterKind.NUMBER, "1.0", 0.0D, 2.0D));
        assertThrows(IllegalArgumentException.class,
                () -> new ParticleParameter("x", ParticleParameterKind.INTEGER, "1.5", 0.0D, 2.0D));
        assertFalse(new ParticlePreset("octant:ok", ParticleShape.POINT,
                List.of(particle, count, speed)).parameter("missing").isPresent());
    }
}
