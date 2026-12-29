package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.brain.fixtures.Games;
import engine.catalog.Faction;
import engine.catalog.Stage;
import engine.catalog.UnitDefId;
import engine.state.LeadershipCardId;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A front-line hero's own bonus counts when the AI judges a skirmish. */
class SkirmishOutlookHeroTest {

    @Test
    void aHeroBringsTheBonusPrintedOnHisCard() {
        assertEquals(new SkirmishOutlook.Reach(0, 2), gain(Optional.of(new LeadershipCardId(Faction.RAYNOR, Stage.II, 0))));
        assertEquals(new SkirmishOutlook.Reach(0, 1), gain(Optional.of(new LeadershipCardId(Faction.MENGSK, Stage.II, 0))));
        assertEquals(new SkirmishOutlook.Reach(1, 1), gain(Optional.of(new LeadershipCardId(Faction.TASSADAR, Stage.II, 0))));
        assertEquals(new SkirmishOutlook.Reach(0, 0), gain(Optional.empty()));
    }

    private static SkirmishOutlook.Reach gain(Optional<LeadershipCardId> hero) {
        UnitId id = new UnitId(new PlayerId("player1"), new UnitDefId("terran_vulture"), 0);
        return SkirmishOutlook.heroGain(
                Games.CATALOG, new Unit(id, new UnitLocation.InArea(new PlanetId("moria"), 0), Optional.empty(), hero));
    }
}
