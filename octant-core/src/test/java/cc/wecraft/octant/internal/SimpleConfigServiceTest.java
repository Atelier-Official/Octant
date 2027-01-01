package cc.wecraft.octant.internal;

import cc.wecraft.octant.api.ConfigException;
import cc.wecraft.octant.api.ConfigFile;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * config 快照重载语义：运行期删除的配方文件视为移除配置，不阻断重载；
 * 模块配置文件缺失仍显式失败并保留上一份快照。
 */
class SimpleConfigServiceTest {

    @TempDir
    Path root;

    @Test
    void reloadDropsDeletedRecipeFilesWithoutFailing() throws IOException {
        write("octant.yml", "schema-version: 1\nmodules:\n  kernel: true\n");
        write("recipes/keep.yml", "schema-version: 1\nmodule: craft\nrecipes:\n  keep:\n    station: s\n");
        write("recipes/gone.yml", "schema-version: 1\nmodule: craft\nrecipes:\n  gone:\n    station: s\n");
        SimpleConfigService configs = service();
        configs.load("octant");
        configs.load("recipes/keep");
        configs.load("recipes/gone");

        Files.delete(root.resolve("recipes/gone.yml"));
        configs.reload();

        assertTrue(configs.isLoaded("octant"));
        assertTrue(configs.isLoaded("recipes/keep"));
        assertFalse(configs.isLoaded("recipes/gone"));
        assertNull(configs.get("recipes/gone"));
        assertEquals(1, configs.get("octant").schemaVersion());

        // 已移除的配方名不再留在路径表里：重建文件后重载不应意外复活旧快照。
        configs.load("recipes/keep");
        configs.reload();
        assertFalse(configs.isLoaded("recipes/gone"));
        assertEquals(2, configs.loadedNames().size());
        assertTrue(configs.loadedNames().contains("octant"));
        assertTrue(configs.loadedNames().contains("recipes/keep"));
    }

    @Test
    void reloadFailsLoudOnMissingModuleConfigAndKeepsOldSnapshot() throws IOException {
        write("octant.yml", "schema-version: 1\n");
        write("modules/tx.yml", "schema-version: 1\nledger:\n  enabled: true\n");
        SimpleConfigService configs = service();
        configs.load("octant");
        configs.load("modules/tx");

        Files.delete(root.resolve("modules/tx.yml"));
        ConfigException error = assertThrows(ConfigException.class, configs::reload);

        assertTrue(error.getMessage().contains("config file not found"), error.getMessage());
        assertTrue(configs.isLoaded("modules/tx"));
        assertNotNull(configs.get("modules/tx"));
        assertEquals(true, configs.get("modules/tx").getBoolean("ledger.enabled", false));
        // 原快照的 octant 也保持不变。
        assertEquals(1, configs.get("octant").schemaVersion());
    }

    @Test
    void reloadUpdatesExistingValues() throws IOException {
        write("octant.yml", "schema-version: 1\nmessage: old\n");
        SimpleConfigService configs = service();
        configs.load("octant");
        assertEquals("old", configs.get("octant").getString("message"));

        write("octant.yml", "schema-version: 1\nmessage: new\n");
        configs.reload();
        ConfigFile reloaded = configs.get("octant");
        assertEquals("new", reloaded.getString("message"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private SimpleConfigService service() {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> "getLogger".equals(method.getName())
                        ? Logger.getLogger("octant-test") : null);
        return new SimpleConfigService(plugin, root);
    }
}
