package cc.wecraft.octant.cli;

import cc.wecraft.octant.cli.simulate.SimulationRequest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulationRequestTest {

    @Test
    void defaultsMatchDocumentedContract() {
        SimulationRequest request = SimulationRequest.defaults();
        assertEquals(1, request.targetCount());
        assertEquals(100.0D, request.energy());
        assertEquals(20.0D, request.casterHealth());
        assertEquals(20.0D, request.casterMaxHealth());
        assertEquals(20.0D, request.targetHealth());
        assertEquals(20.0D, request.targetMaxHealth());
        assertEquals(0L, request.seed());
        assertEquals(1200L, request.maxTicks());
        assertTrue(request.variables().isEmpty());
        assertEquals("api", request.trigger());
        assertEquals("world", request.world());
        assertTrue(request.permission());
        assertEquals(0L, request.cooldownRemaining());
        assertEquals("zombie", request.targetType());
        assertTrue(request.animationIds().isEmpty());
        assertEquals(0, request.animationStep());

        SimulationRequest tests = SimulationRequest.forTests(3, 50.0D, 42L, 100L);
        assertEquals(3, tests.targetCount());
        assertEquals(50.0D, tests.energy());
        assertEquals(42L, tests.seed());
        assertEquals(100L, tests.maxTicks());
        assertTrue(tests.permission());
    }

    @Test
    void rejectsOutOfRangeNumericInputs() {
        SimulationRequest base = SimulationRequest.defaults();
        assertThrows(IllegalArgumentException.class, () -> base.withTargets(-1));
        assertThrows(IllegalArgumentException.class, () -> base.withTargets(257));
        assertEquals(0, base.withTargets(0).targetCount());
        assertEquals(256, base.withTargets(256).targetCount());

        assertThrows(IllegalArgumentException.class, () -> base.withEnergy(-0.1D));
        assertThrows(IllegalArgumentException.class, () -> base.withEnergy(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> base.withEnergy(Double.POSITIVE_INFINITY));
        assertEquals(0.0D, base.withEnergy(0.0D).energy());

        assertThrows(IllegalArgumentException.class, () -> new SimulationRequest(
                1, 100.0D, 20.0D, 0.0D, 20.0D, 20.0D, 0L, 1200L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new SimulationRequest(
                1, 100.0D, -1.0D, 20.0D, 20.0D, 20.0D, 0L, 1200L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new SimulationRequest(
                1, 100.0D, 20.0D, 20.0D, 20.0D, 0.0D, 0L, 1200L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new SimulationRequest(
                1, 100.0D, 20.0D, 20.0D, -1.0D, 20.0D, 0L, 1200L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new SimulationRequest(
                1, 100.0D, 20.0D, 20.0D, 20.0D, 20.0D, 0L, 0L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new SimulationRequest(
                1, 100.0D, 20.0D, 20.0D, 20.0D, 20.0D, 0L, 72001L,
                Map.of(), "api", "world", true, 0L, "zombie", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> base.withCooldownRemaining(-1L));
        assertThrows(IllegalArgumentException.class, () -> base.withAnimations(List.of("ember"), -1));
    }

    @Test
    void normalizesFieldsAndProtectsCollections() {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put(" combo ", 3);
        variables.put("phase", "burst");
        List<String> animations = new ArrayList<>(List.of(" ember_cast ", "", "ember_loop"));
        SimulationRequest request = new SimulationRequest(
                2, 50.0D, 18.0D, 20.0D, 12.0D, 16.0D, 7L, 600L,
                variables, "  ", "  ", true, 0L, "  ZOMBIE ", animations, 4);
        assertEquals("api", request.trigger());
        assertEquals("world", request.world());
        assertEquals("zombie", request.targetType());
        assertEquals(Map.of("combo", 3, "phase", "burst"), request.variables());
        assertEquals(List.of("ember_cast", "ember_loop"), request.animationIds());
        assertEquals(4, request.animationStep());

        assertThrows(UnsupportedOperationException.class, () -> request.variables().put("x", 1));
        assertThrows(UnsupportedOperationException.class, () -> request.animationIds().add("x"));

        SimulationRequest cleared = request.withVariables(null).withAnimations(null, 0);
        assertTrue(cleared.variables().isEmpty());
        assertTrue(cleared.animationIds().isEmpty());
        assertEquals(0, cleared.animationStep());
        assertFalse(cleared.variables().containsKey("energy"));
    }

    @Test
    void rejectsEnergyVariableAndBlankNames() {
        SimulationRequest base = SimulationRequest.defaults();
        IllegalArgumentException energy = assertThrows(IllegalArgumentException.class,
                () -> base.withVariables(Map.of("energy", 50)));
        assertTrue(energy.getMessage().contains("energy"), energy.getMessage());

        assertThrows(IllegalArgumentException.class, () -> base.withVariables(Map.of("  ", 1)));
        assertThrows(IllegalArgumentException.class, () -> base.withVariables(Map.of(" energy ", 1)));
    }
}
