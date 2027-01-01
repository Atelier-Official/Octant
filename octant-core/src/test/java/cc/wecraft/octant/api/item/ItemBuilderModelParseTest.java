package cc.wecraft.octant.api.item;

import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ItemBuilderModelParseTest {

    @Test
    void parsesNamespacedItemModel() {
        NamespacedKey key = ItemBuilder.parseItemModel("scoria:vessel_rank_02");
        assertEquals(new NamespacedKey("scoria", "vessel_rank_02"), key);
        assertEquals(key, ItemBuilder.parseItemModel("  SCORIA:Vessel_Rank_02  "));
    }

    @Test
    void rejectsMissingNamespaceAndMalformedKeys() {
        assertThrows(IllegalArgumentException.class, () -> ItemBuilder.parseItemModel("bad"));
        assertThrows(IllegalArgumentException.class, () -> ItemBuilder.parseItemModel("bad model"));
        assertThrows(IllegalArgumentException.class, () -> ItemBuilder.parseItemModel("scoria:"));
        assertThrows(IllegalArgumentException.class, () -> ItemBuilder.parseItemModel(":path"));
        assertThrows(IllegalArgumentException.class, () -> ItemBuilder.parseItemModel("a:b:c"));
        assertThrows(IllegalArgumentException.class, () -> ItemBuilder.parseItemModel("bad model:path"));
    }
}
