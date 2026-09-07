package ai.sim.postmortem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.journal.JsonLinesJournal;
import ai.brain.router.Cluster;
import ai.sim.Arena;
import ai.sim.GameRecord;
import ai.sim.ReflexFactory;
import ai.sim.position.Position;
import ai.brain.wire.WireCodec;
import com.fasterxml.jackson.databind.node.ObjectNode;
import engine.ReduceResult;
import engine.state.PlayerId;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The post-mortem rates journaled decisions with the truth (docs/architecture.md §5.9): every
 * candidate replayed from the full state to the end of the round, the regret of the chosen one
 * reported, and — because a real game arrives as the server's journal plus the bot's — the
 * replay path rates exactly what the arena path rated for the same game.
 */
class PostMortemTest {

    private static final Arena ARENA = new Arena();
    private static final PlayerId P1 = new PlayerId("player1");
    /** Small enough for a test: one playout per candidate, three candidates, six Planning placements. */
    private static final Counterfactual.Budget TINY = new Counterfactual.Budget(1, 140, 3, 3, Set.of(Cluster.PLANNING_PLACE_ORDER), 6);

    @Test
    void arenaVerdictsAreDeterministicNonNegativeAndReportable() {
        PostMortem postMortem = new PostMortem(ARENA);
        Arena.Config config = Arena.Config.twoPlayer(3, false);
        PostMortem.Result first = postMortem.arena(config, s -> ReflexFactory.standard(), TINY, Optional.of(P1));
        PostMortem.Result again = postMortem.arena(config, s -> ReflexFactory.standard(), TINY, Optional.of(P1));
        assertEquals(6, first.decisionsSeen());
        assertFalse(first.verdicts().isEmpty(), "six placements, at least one with a completed playout");
        assertEquals(first.verdicts(), again.verdicts(), "the same game rates the same way twice");
        for (Verdict v : first.verdicts()) {
            assertEquals(P1, v.seat());
            assertEquals(Cluster.PLANNING_PLACE_ORDER, v.cluster());
            assertTrue(v.regret() >= 0, v.toString());
            assertTrue(v.scores().stream().anyMatch(s -> s.command().equals(v.chosen())), "the chosen command is among the scored");
            assertTrue(v.scores().stream().anyMatch(s -> s.command().equals(v.best())), "so is the best");
            assertTrue(v.scores().size() >= 2 && v.scores().size() <= 3, v.scores().toString());
            assertTrue(v.bestScore() >= v.chosenScore() - 1e-9);
        }
        String report = PostMortem.report(List.of(first), 5);
        assertTrue(report.contains("| PLANNING_BLACE_ORDER".replace("BLACE", "PLACE")), report);
        assertTrue(report.contains("## Worst decisions"), report);
        assertTrue(report.contains("| playbook.orderPlanner |"), report);
        assertFalse(report.contains("PlayerId[leader="), "the table reads names, not id wrappers");
        assertTrue(report.contains("`PlaceOrder[type="), report);

        List<Position> positions = PostMortem.positions(List.of(first), 3, "reflex");
        assertEquals(Math.min(3, first.verdicts().size()), positions.size());
        for (Position p : positions) {
            assertEquals("PlaceOrder", p.expect().kind());
            assertTrue(p.expect().type().isPresent() && p.expect().planet().isPresent(), p.toJson());
            assertEquals(3, p.seed());
            assertEquals("player1", p.seat());
            Position reloaded = Position.fromJson(p.toJson());
            assertEquals(p, reloaded);
        }
    }

    @Test
    void aServerJournalAndABotJournalRateTheSameDecisionsAsTheArena(@TempDir Path dir) throws IOException {
        PostMortem postMortem = new PostMortem(ARENA);
        Arena.Config config = Arena.Config.twoPlayer(3, false);
        // The arena game, recorded the way the server and the brain would have: commands as the
        // server's durable JSONL, decisions as the brain's SC_JOURNAL lines.
        List<String> serverLines = new ArrayList<>();
        ObjectNode header = WireCodec.mapper().createObjectNode();
        header.put("apiVersion", 1);
        var players = header.putArray("players");
        config.seats().forEach(s -> players.add(s.leader()));
        ObjectNode ruleset = header.putObject("ruleset");
        ruleset.put("broodWar", false);
        ruleset.putArray("variants");
        header.put("seed", config.seed());
        serverLines.add(header.toString());
        long[] seq = {1};
        GameRecord record = ARENA.play(config, s -> ReflexFactory.standard(), (round, state) -> { }, (seat, before, command) -> { },
                (seat, before, input, memory, decision) -> {
                    ReduceResult r = ARENA.engine().reduce(before, decision.command());
                    int events = r instanceof ReduceResult.Reduced red ? red.events().size() : 0;
                    ObjectNode line = WireCodec.mapper().createObjectNode();
                    line.put("firstSeq", seq[0]);
                    line.put("eventCount", events);
                    line.set("command", WireCodec.encodeCommand(decision.command()));
                    serverLines.add(line.toString());
                    seq[0] += events;
                });
        assertEquals(0, record.rejections().size());
        Path serverJournal = dir.resolve("game.jsonl");
        Files.write(serverJournal, serverLines, StandardCharsets.UTF_8);
        StringWriter bot = new StringWriter();
        JsonLinesJournal journal = new JsonLinesJournal(bot);
        record.journal().forEach(journal::record);
        Path botJournal = dir.resolve("decisions.jsonl");
        Files.writeString(botJournal, bot.toString(), StandardCharsets.UTF_8);

        PostMortem.Result replayed = postMortem.replay(serverJournal, botJournal, P1, TINY);
        PostMortem.Result direct = postMortem.arena(config, s -> ReflexFactory.standard(), TINY, Optional.of(P1));
        assertEquals(direct.decisionsSeen(), replayed.decisionsSeen());
        assertEquals(direct.verdicts().size(), replayed.verdicts().size());
        for (int i = 0; i < direct.verdicts().size(); i++) {
            Verdict a = direct.verdicts().get(i);
            Verdict b = replayed.verdicts().get(i);
            assertEquals(a.seq(), b.seq());
            assertEquals(a.chosen(), b.chosen());
            assertEquals(a.best(), b.best());
            assertEquals(a.regret(), b.regret(), 1e-9);
            assertEquals(a.provider(), b.provider());
            assertEquals(a.scores().size(), b.scores().size());
        }
    }
}
