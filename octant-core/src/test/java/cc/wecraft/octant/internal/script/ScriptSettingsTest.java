package cc.wecraft.octant.internal.script;

import cc.wecraft.octant.api.ConfigFile;
import cc.wecraft.octant.api.script.ExpressionLimits;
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
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * modules/script.yml 解析与校验：默认值、随包资源一致性、限额区间、
 * 白名单合法性/去重/上限。
 */
class ScriptSettingsTest {

    @TempDir
    Path root;

    @Test
    void defaultsMatchDocumentedValues() {
        ScriptSettings defaults = ScriptSettings.defaults();
        assertEquals(ExpressionLimits.defaults(), defaults.limits());
        assertEquals(17, defaults.whitelist().size());
        assertTrue(defaults.whitelist().containsAll(List.of(
                "health", "max_health", "health_percent", "food", "level", "sneaking", "on_ground",
                "world", "trigger", "energy", "combo",
                "target_exists", "target_health", "target_max_health", "target_health_percent",
                "target_type", "target_tags")));
        assertEquals(ExpressionLimits.defaults(), new ScriptSettings(ExpressionLimits.defaults(), List.of()).limits());
    }

    @Test
    void bundledResourceMatchesDefaults() throws IOException {
        Path target = root.resolve("modules/script.yml");
        Files.createDirectories(target.getParent());
        try (InputStream stream = ScriptSettingsTest.class.getClassLoader().getResourceAsStream("modules/script.yml")) {
            assertTrue(stream != null, "resources/modules/script.yml 必须随核心打包");
            Files.copy(stream, target);
        }
        SimpleConfigService configs = service();
        ConfigFile file = configs.load("modules/script");
        assertEquals(1, file.schemaVersion());
        assertEquals("script", file.module());
        ScriptSettings settings = ScriptSettings.from(file);
        assertEquals(ExpressionLimits.defaults(), settings.limits());
        assertEquals(ScriptSettings.DEFAULT_WHITELIST, settings.whitelist());
    }

    @Test
    void missingLimitsFallBackAndWhitelistMissingUsesDefault() throws IOException {
        ConfigFile file = load("schema-version: 1\nmodule: script\n");
        ScriptSettings settings = ScriptSettings.from(file);
        assertEquals(ExpressionLimits.defaults(), settings.limits());
        assertEquals(ScriptSettings.DEFAULT_WHITELIST, settings.whitelist());
    }

    @Test
    void customLimitsAndWhitelistAreAcceptedAndDeduplicated() throws IOException {
        ConfigFile file = load("""
                schema-version: 1
                module: script
                limits:
                  max-length: 256
                  max-steps: 64
                  max-depth: 8
                  timeout-ms: 2
                  cache-size: 0
                variables:
                  whitelist:
                    - health
                    - health
                    - "  level  "
                    - custom_flag
                """);
        ScriptSettings settings = ScriptSettings.from(file);
        assertEquals(new ExpressionLimits(256, 64, 8, 2, 0), settings.limits());
        assertEquals(List.of("health", "level", "custom_flag"), settings.whitelist());
    }

    @Test
    void emptyWhitelistIsAllowed() throws IOException {
        ConfigFile file = load("""
                schema-version: 1
                module: script
                variables:
                  whitelist: []
                """);
        ScriptSettings settings = ScriptSettings.from(file);
        assertTrue(settings.whitelist().isEmpty());
    }

    @Test
    void limitsOutOfRangeAreRejectedWithPath() throws IOException {
        assertInvalid("limits:\n  max-length: 15\n", "limits.max-length");
        assertInvalid("limits:\n  max-length: 4097\n", "limits.max-length");
        assertInvalid("limits:\n  max-steps: 0\n", "limits.max-steps");
        assertInvalid("limits:\n  max-steps: 10001\n", "limits.max-steps");
        assertInvalid("limits:\n  max-depth: 0\n", "limits.max-depth");
        assertInvalid("limits:\n  max-depth: 65\n", "limits.max-depth");
        assertInvalid("limits:\n  timeout-ms: 0\n", "limits.timeout-ms");
        assertInvalid("limits:\n  timeout-ms: 1001\n", "limits.timeout-ms");
        assertInvalid("limits:\n  cache-size: -1\n", "limits.cache-size");
        assertInvalid("limits:\n  cache-size: 4097\n", "limits.cache-size");
        assertInvalid("limits:\n  max-steps: not-a-number\n", "limits.max-steps");
    }

    @Test
    void invalidWhitelistEntriesAreRejected() throws IOException {
        assertInvalidWhitelist("variables:\n  whitelist:\n    - \"\"\n", "空变量名");
        assertInvalidWhitelist("variables:\n  whitelist:\n    - 1bad\n", "非法变量名");
        assertInvalidWhitelist("variables:\n  whitelist:\n    - has-dash\n", "非法变量名");
        assertInvalidWhitelist("variables:\n  whitelist:\n    - true\n", "保留字");
        assertInvalidWhitelist("variables:\n  whitelist:\n    - not\n", "保留字");
    }

    @Test
    void whitelistEntryLimitIsEnforced() throws IOException {
        StringBuilder yaml = new StringBuilder("schema-version: 1\nmodule: script\nvariables:\n  whitelist:\n");
        for (int i = 0; i < 129; i++) {
            yaml.append("    - var_").append(i).append('\n');
        }
        ConfigFile file = load(yaml.toString());
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> ScriptSettings.from(file));
        assertTrue(error.getMessage().contains("最多 128"), error.getMessage());
    }

    private void assertInvalid(String limitsYaml, String expectedPath) throws IOException {
        ConfigFile file = load("schema-version: 1\nmodule: script\n" + limitsYaml);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> ScriptSettings.from(file));
        assertTrue(error.getMessage().contains(expectedPath), error.getMessage());
    }

    private void assertInvalidWhitelist(String variablesYaml, String expectedFragment) throws IOException {
        ConfigFile file = load("schema-version: 1\nmodule: script\n" + variablesYaml);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> ScriptSettings.from(file));
        assertTrue(error.getMessage().contains(expectedFragment), error.getMessage());
    }

    private ConfigFile load(String yaml) throws IOException {
        Path file = root.resolve("modules/script.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return service().load("modules/script");
    }

    private SimpleConfigService service() {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> "getLogger".equals(method.getName())
                        ? Logger.getLogger("octant-script-test") : null);
        return new SimpleConfigService(plugin, root);
    }
}
