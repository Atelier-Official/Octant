package cc.wecraft.octant.api.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MenuIconTest {

    @Test
    void fiveArgConstructorDefaultsModelFields() {
        MenuIcon legacy = new MenuIcon("clock", "<yellow>Legacy</yellow>",
                List.of("<gray>line</gray>"), 2, true);
        assertEquals("clock", legacy.material());
        assertEquals("<yellow>Legacy</yellow>", legacy.name());
        assertEquals(List.of("<gray>line</gray>"), legacy.lore());
        assertEquals(2, legacy.amount());
        assertTrue(legacy.glow());
        assertEquals("", legacy.itemModel());
        assertEquals(0, legacy.customModelData());
    }

    @Test
    void factoriesAndExistingNormalizationStayUnchanged() {
        MenuIcon bare = MenuIcon.of(null);
        assertEquals("stone", bare.material());
        assertEquals("", bare.name());
        assertEquals(List.of(), bare.lore());
        assertEquals(1, bare.amount());
        assertFalse(bare.glow());
        assertEquals("", bare.itemModel());
        assertEquals(0, bare.customModelData());

        MenuIcon normalized = new MenuIcon(" paper ", null, null, 999, false,
                "  scoria:vessel_rank_02  ", -5);
        assertEquals("paper", normalized.material());
        assertEquals("", normalized.name());
        assertEquals(List.of(), normalized.lore());
        assertEquals(64, normalized.amount());
        assertEquals("scoria:vessel_rank_02", normalized.itemModel());
        assertEquals(0, normalized.customModelData());
    }

    @Test
    void withModelMethodsRoundTripAndNormalize() {
        MenuIcon base = MenuIcon.named("clock", "<gold>Icon</gold>");
        MenuIcon modeled = base.withItemModel(" scoria:vessel_rank_02 ")
                .withCustomModelData(1001);
        assertEquals("scoria:vessel_rank_02", modeled.itemModel());
        assertEquals(1001, modeled.customModelData());

        MenuIcon viaCombined = base.withModel(" scoria:vessel_rank_02 ", 1001);
        assertEquals(modeled, viaCombined);

        MenuIcon cleared = modeled.withItemModel("   ").withCustomModelData(-9);
        assertEquals("", cleared.itemModel());
        assertEquals(0, cleared.customModelData());

        MenuIcon nullModel = modeled.withItemModel(null);
        assertEquals("", nullModel.itemModel());
        assertEquals(1001, nullModel.customModelData());
    }

    @Test
    void withLoreAndGlowingPreserveModelFields() {
        MenuIcon modeled = new MenuIcon("clock", "<gold>Icon</gold>", List.of("a"), 1, false,
                "scoria:vessel_rank_02", 1001);

        MenuIcon changedLore = modeled.withLore(List.of("b", "c"));
        assertEquals(List.of("b", "c"), changedLore.lore());
        assertEquals("scoria:vessel_rank_02", changedLore.itemModel());
        assertEquals(1001, changedLore.customModelData());

        MenuIcon glowing = modeled.glowing(true);
        assertTrue(glowing.glow());
        assertEquals("scoria:vessel_rank_02", glowing.itemModel());
        assertEquals(1001, glowing.customModelData());
        assertEquals(modeled.lore(), glowing.lore());
    }
}
