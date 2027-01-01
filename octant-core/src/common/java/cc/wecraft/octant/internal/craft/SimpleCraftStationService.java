package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.craft.CraftStationService;
import org.bukkit.Material;
import org.bukkit.block.Block;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Logger;

/**
 * 工位方块注册表默认实现。
 *
 * <p>同一方块只允许一个工位；重复绑定时保留后注册者并记录警告。`unregister`
 * 会同时清理反向索引，避免残留“幽灵工位”。这里不读取配置，配置绑定由
 * {@code CraftModule} 在启用时调用。</p>
 */
public final class SimpleCraftStationService implements CraftStationService {

    private final Logger logger;
    private final Map<Material, String> byMaterial = new LinkedHashMap<>();
    private final Map<String, Set<Material>> byStation = new LinkedHashMap<>();

    public SimpleCraftStationService(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public void register(String station, Material material) {
        Objects.requireNonNull(station, "station");
        Objects.requireNonNull(material, "material");
        String normalized = station.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("station must not be blank");
        }
        String previous = byMaterial.put(material, normalized);
        if (previous != null && !previous.equals(normalized)) {
            logger.warning("Craft station " + normalized + " overrides " + previous
                    + " for block " + material.name());
            Set<Material> previousMaterials = byStation.get(previous);
            if (previousMaterials != null) {
                previousMaterials.remove(material);
                if (previousMaterials.isEmpty()) {
                    byStation.remove(previous);
                }
            }
        }
        byStation.computeIfAbsent(normalized, key -> new LinkedHashSet<>()).add(material);
    }

    @Override
    public void unregister(String station) {
        if (station == null) {
            return;
        }
        Set<Material> materials = byStation.remove(station);
        if (materials == null) {
            return;
        }
        for (Material material : materials) {
            byMaterial.remove(material, station);
        }
    }

    @Override
    public Set<String> stations() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(byStation.keySet()));
    }

    @Override
    public Optional<String> stationAt(Block block) {
        if (block == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byMaterial.get(block.getType()));
    }
}
