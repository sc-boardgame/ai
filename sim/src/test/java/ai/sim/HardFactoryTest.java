package ai.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Plan;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.RecordedStrategist;
import ai.strategist.RecordingStrategist;
import ai.strategist.Strategist;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** S6 done-when: Hard plays a whole game with a recorded strategist, rejection-free and reproducibly. */
class HardFactoryTest {

    private static final Arena ARENA = new Arena();

    /** A stand-in for the model: an economy turn on the first placeable planet, every call. */
    private static final Strategist CANNED = new Strategist() {
        @Override
        public CompletableFuture<PlanResponse> plan(PlanRequest request) {
            SituationReport r = request.report();
            String planet = r.universe().planets().stream().filter(SituationReport.PlanetInfo::placeable)
                    .map(SituationReport.PlanetInfo::id).findFirst().orElse("");
            RoundPlan e = RoundPlan.empty();
            RoundPlan body = new RoundPlan(List.of(new RoundPlan.PlayChoice("ECONOMY_TURN", planet, "", 1)),
                    List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, planet, "economy", RoundPlan.StackPreference.EARLY)),
                    e.buildPriorities(), e.researchPriorities(), e.aggression(), e.holdAreas(), e.targetAreas(), e.postures(),
                    e.retreatPolicy(), e.contingencies(), "canned");
            return CompletableFuture.completedFuture(new PlanResponse.Planned(
                    new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), body, new Usage("canned", 10, 0, 0, 5), "")));
        }

        @Override
        public String name() {
            return "canned";
        }
    };

    @Test
    void hardWithoutAStrategistPlaysRejectionFree() {
        Ladder.Result r = new Ladder(ARENA).run(HardFactory.withoutStrategist(ARENA.catalog()), ReflexFactory.standard(), 3, 4100, false, 2);
        assertEquals(0, r.rejections(), r.summary());
        assertTrue(r.records().stream().flatMap(g -> g.journal().stream()).anyMatch(d -> d.provider().startsWith("tactician")));
    }

    @Test
    void aRecordedStrategistReplaysTheSameGame() {
        RecordingStrategist recorder = new RecordingStrategist(CANNED);
        Arena.Config config = Arena.Config.twoPlayer(4200, false);
        GameRecord live = ARENA.play(config, HardFactory.over("hard:canned", recorder, ARENA.catalog()));
        assertEquals(0, live.rejections().size(), live.rejections().toString());
        assertTrue(recorder.recordings().size() >= 2, "plans were asked for");
        assertTrue(live.journal().stream().anyMatch(d -> d.provider().contains("+plan.v")), "plans were used");

        GameRecord replay = ARENA.play(config, HardFactory.over("hard:recorded", new RecordedStrategist(recorder.recordings()), ARENA.catalog()));
        assertEquals(live.commands(), replay.commands());
        assertEquals(live.journal().stream().map(d -> d.provider() + " " + d.command()).toList(),
                replay.journal().stream().map(d -> d.provider() + " " + d.command()).toList());
        assertEquals(live.winners(), replay.winners());
    }
}
