package ai.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.journal.DecisionRecord;
import ai.brain.router.Cluster;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The A1 acceptance instrument (docs/implementation-plan.md A1.7): seeded games with no
 * rejections, deterministic records, and a reflex bot that beats random play.
 */
class ArenaTest {

    private static final Arena ARENA = new Arena();

    @Test
    void reflexGamesProduceNoRejectionsInEitherRuleset() {
        Ladder ladder = new Ladder(ARENA);
        Ladder.Result base = ladder.run(ReflexFactory.standard(), ReflexFactory.randomProfile(), 12, 500, false, 2);
        assertEquals(0, base.rejections(), () -> describe(base));
        Ladder.Result bw = ladder.run(ReflexFactory.standard(), ReflexFactory.randomProfile(), 6, 700, true, 2);
        assertEquals(0, bw.rejections(), () -> describe(bw));
        assertTrue(base.finished() >= 9, "most base games finish; got " + base.summary());
    }

    @Test
    void threePlayerGamesRunWithoutRejections() {
        Ladder.Result r = new Ladder(ARENA).run(ReflexFactory.standard(), RandomBot.FACTORY, 4, 900, false, 3);
        assertEquals(0, r.rejections(), () -> describe(r));
    }

    /**
     * Subtle Planning (BW11, {@code LEAD-BW-020}): a seat holding it spends it at the Regrouping
     * Leadership choice and still chooses a card from the deferred roster afterwards.
     */
    @Test
    void reflexSpendsSubtlePlanningAndStillChoosesALeadershipCard() {
        int used = 0;
        for (long seed = 1; seed <= 40; seed++) {
            GameRecord r = ARENA.play(Arena.Config.of(2, seed * 7919 + 2, true), ReflexFactory.standard());
            assertEquals(0, r.rejections().size(), () -> r.rejections().toString());
            List<DecisionRecord> journal = r.journal();
            for (int i = 0; i < journal.size(); i++) {
                DecisionRecord d = journal.get(i);
                if (!d.command().startsWith("UseSubtlePlanning")) {
                    continue;
                }
                used++;
                boolean choseAfter = journal.subList(i + 1, journal.size()).stream()
                        .anyMatch(e -> e.seat().equals(d.seat()) && e.command().startsWith("ChooseLeadershipCard"));
                assertTrue(choseAfter, "seed " + r.seed() + ": deferred seat never chose a Leadership card");
            }
        }
        assertTrue(used > 0, "no reflex seat spent Subtle Planning in 40 Brood War games");
    }

    @Test
    void sameSeedSameGame() {
        Arena.Config config = Arena.Config.twoPlayer(321, false);
        GameRecord a = ARENA.play(config, ReflexFactory.standard());
        GameRecord b = ARENA.play(config, ReflexFactory.standard());
        assertEquals(a.commands(), b.commands());
        assertEquals(a.winners(), b.winners());
        assertEquals(a.journal().stream().map(d -> d.command()).toList(), b.journal().stream().map(d -> d.command()).toList());
    }

    @Test
    void reflexBeatsRandom() {
        Ladder.Result r = new Ladder(ARENA).run(ReflexFactory.standard(), RandomBot.FACTORY, 24, 2000, false, 2);
        assertEquals(0, r.rejections(), () -> describe(r));
        assertTrue(r.winRateA() >= 0.9, r.summary());
    }

    @Test
    void journalCoversEveryDecisionWithAProvider() {
        GameRecord r = ARENA.play(Arena.Config.twoPlayer(5, false), ReflexFactory.standard());
        assertEquals(r.commands(), r.journal().size());
        assertTrue(r.journal().stream().noneMatch(d -> d.cluster() == Cluster.UNKNOWN),
                () -> "unknown clusters: " + r.journal().stream().filter(d -> d.cluster() == Cluster.UNKNOWN).map(Object::toString).toList());
        assertTrue(r.journal().stream().allMatch(d -> d.provider().startsWith("reflex") || d.provider().startsWith("playbook")));
        // docs/architecture.md §5.13: placements carry the play instance they serve.
        assertTrue(r.journal().stream().anyMatch(d -> d.playInstance().isPresent()));
    }

    private static String describe(Ladder.Result r) {
        List<String> rejections = r.records().stream()
                .flatMap(g -> g.rejections().stream().map(x -> "seed " + g.seed() + ": " + x.command() + " -> " + x.rejection()))
                .toList();
        return r.summary() + "\n" + String.join("\n", rejections);
    }
}
