package cc.wecraft.octant.internal.animation;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.animation.AnimationLimits;
import cc.wecraft.octant.api.animation.ParticlePreset;
import cc.wecraft.octant.api.animation.ParticleShape;
import cc.wecraft.octant.internal.SimpleConfigService;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * modules/animation.yml 解析：默认值、随包资源、自定义预设、非法配置拒绝。
 */
class AnimationSettingsTest {

    @TempDir
    Path root;

    @Test
    void defaultsMatchDocumentedConstants() {
        AnimationSettings defaults = AnimationSettings.defaults();
        assertEquals(AnimationLimits.defaults(), defaults.limits());
        assertEquals(AnimationConflictPolicy.REPLACE, defaults.conflictPolicy());
        assertTrue(defaults.presets().isEmpty());
        assertEquals("replace", AnimationConflictPolicy.REPLACE.key());
        assertEquals("ignore", AnimationConflictPolicy.IGNORE.key());
        assertEquals(AnimationConflictPolicy.IGNORE, AnimationConflictPolicy.parse(" IGNORE "));
        assertThrows(IllegalArgumentException.class, () -> AnimationConflictPolicy.parse(""));
        assertThrows(IllegalArgumentException.class, () -> AnimationConflictPolicy.parse("queue"));
    }

    @Test
    void bundledResourceMatchesDefaultsAndFrostRingPreset() throws IOException {
        Path target = root.resolve("modules/animation.yml");
        Files.createDirectories(target.getParent());
        try (InputStream stream = AnimationSettingsTest.class.getClassLoader().getResourceAsStream("modules/animation.yml")) {
            assertTrue(stream != null, "resources/modules/animation.yml 必须随核心打包");
            Files.copy(stream, target);
        }
        ConfigFile file = service().load("modules/animation");
        assertEquals(1, file.schemaVersion());
        assertEquals("animation", file.module());
        AnimationSettings settings = AnimationSettings.from(file);
        assertEquals(AnimationLimits.defaults(), settings.limits());
        assertEquals(AnimationConflictPolicy.REPLACE, settings.conflictPolicy());
        assertEquals(1, settings.presets().size());
        ParticlePreset frost = settings.presets().get(0);
        assertEquals("octant:frost-ring", frost.id());
        assertEquals(ParticleShape.RING, frost.shape());
        assertEquals("snowflake", frost.defaults().get("particle"));
        assertEquals("20", frost.defaults().get("count"));
        assertEquals("1.2", frost.defaults().get("radius"));
    }

    @Test
    void missingSectionsFallBackToDefaults() throws IOException {
        AnimationSettings settings = AnimationSettings.from(load("schema-version: 1\nmodule: animation\n"));
        assertEquals(AnimationLimits.defaults(), settings.limits());
        assertEquals(AnimationConflictPolicy.REPLACE, settings.conflictPolicy());
        assertTrue(settings.presets().isEmpty());
    }

    @Test
    void customLimitsPolicyAndPresetsAreAccepted() throws IOException {
        AnimationSettings settings = AnimationSettings.from(load("""
                schema-version: 1
                module: animation
                limits:
                  max-tracks: 4
                  max-keyframes: 16
                  max-duration-ticks: 200
                  max-active: 8
                  max-particles: 64
                conflict-policy: Ignore
                presets:
                  gear-ring:
                    shape: ring
                    particle: END_ROD
                    count: 18
                    radius: 2.5
                    y-offset: 0.4
                    speed: 0.03
                  octant:custom_helix:
                    shape: helix
                    particle: crit
                    count: 24
                    radius: 1.1
                    height: 3.0
                    turns: 4.0
                    y-offset: -0.5
                    speed: 0.01
                """));
        assertEquals(new AnimationLimits(4, 16, 200L, 8, 64), settings.limits());
        assertEquals(AnimationConflictPolicy.IGNORE, settings.conflictPolicy());
        assertEquals(2, settings.presets().size());
        ParticlePreset gear = settings.presets().get(0);
        assertEquals("octant:gear-ring", gear.id());
        assertEquals("end_rod", gear.defaults().get("particle"));
        assertEquals("18", gear.defaults().get("count"));
        assertEquals("2.5", gear.defaults().get("radius"));
        assertEquals("0.4", gear.defaults().get("y-offset"));
        ParticlePreset helix = settings.presets().get(1);
        assertEquals("octant:custom_helix", helix.id());
        assertEquals("3.0", helix.defaults().get("height"));
        assertEquals("4.0", helix.defaults().get("turns"));
    }

    @Test
    void limitsAndPolicyOutOfRangeAreRejectedWithPath() throws IOException {
        assertInvalid("limits:\n  max-tracks: 0\n", "limits.max-tracks");
        assertInvalid("limits:\n  max-tracks: 65\n", "limits.max-tracks");
        assertInvalid("limits:\n  max-keyframes: 0\n", "limits.max-keyframes");
        assertInvalid("limits:\n  max-duration-ticks: 0\n", "limits.max-duration-ticks");
        assertInvalid("limits:\n  max-active: 2049\n", "limits.max-active");
        assertInvalid("limits:\n  max-particles: 4097\n", "limits.max-particles");
        assertInvalid("limits:\n  max-tracks: nope\n", "limits.max-tracks");
        assertInvalid("conflict-policy: queue\n", "conflict-policy");
    }

    @Test
    void invalidPresetDefinitionsAreRejectedWithPath() throws IOException {
        assertInvalid("presets:\n  bad:\n    particle: flame\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: ring\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: cone\n    particle: flame\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: ring\n    particle: flame\n    foo: 1\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: ring\n    particle: flame\n    count: 0\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: point\n    particle: flame\n    turns: 2\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: ring\n    particle: \"Bad Key\"\n", "presets.bad");
        assertInvalid("presets:\n  bad:\n    shape: ring\n    particle: flame\n    count: true\n", "presets.bad");
        assertInvalid("presets:\n  bad id:\n    shape: ring\n    particle: flame\n", "presets.bad id");
        assertInvalid("presets:\n  gear-ring:\n    shape: ring\n    particle: flame\n  octant:gear-ring:\n    shape: ring\n    particle: flame\n",
                "归一化为同一预设 ID");
        assertInvalid("presets: nope\n", "presets");
    }

    private void assertInvalid(String body, String expectedFragment) throws IOException {
        ConfigFile file = load("schema-version: 1\nmodule: animation\n" + body);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> AnimationSettings.from(file));
        assertTrue(error.getMessage().contains(expectedFragment), error.getMessage());
    }

    private ConfigFile load(String yaml) throws IOException {
        Path file = root.resolve("modules/animation.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return service().load("modules/animation");
    }

    private SimpleConfigService service() {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> "getLogger".equals(method.getName())
                        ? Logger.getLogger("octant-animation-test") : null);
        return new SimpleConfigService(plugin, root);
    }
}
