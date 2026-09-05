package ai.brain.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import engine.catalog.Faction;
import org.junit.jupiter.api.Test;

class TechValuesTest {

    @Test
    void bundledTableCoversEveryFactionWithBoundedDeltas() {
        TechValues t = TechValues.bundled();
        for (Faction f : Faction.values()) {
            assertTrue(t.byFaction().containsKey(f) && !t.byFaction().get(f).isEmpty(), f.name());
            for (double v : t.byFaction().get(f).values()) {
                assertTrue(v >= -1 && v <= 1);
            }
        }
        assertEquals(0.0, t.value(Faction.RAYNOR, "No Such Tech"));
    }
}
