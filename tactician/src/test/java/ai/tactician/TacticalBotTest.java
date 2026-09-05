package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.ReduceResult;
import engine.command.Command;
import engine.event.Event;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TacticalBotTest {

    /** Plays a whole game with the given bots; returns the number of commands, failing on any rejection. */
    private static int play(Map<PlayerId, Bot> bots, long seed) {
        GameState state = Games.newGame(seed, false);
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        bots.keySet().forEach(p -> memories.put(p, SeatMemory.fresh(p)));
        int commands = 0;
        while (commands < 3000 && !Games.isOver(state)) {
            boolean acted = false;
            for (PlayerId p : List.of(Games.P1, Games.P2)) {
                List<Command> legal = Games.ENGINE.legalCommands(state, p);
                if (legal.isEmpty()) {
                    continue;
                }
                Decision d = bots.get(p).decide(new SeatInput(Games.ENGINE.viewFor(state, p), legal, commands), memories.get(p));
                ReduceResult r = Games.ENGINE.reduce(state, d.command());
                assertTrue(r instanceof ReduceResult.Reduced, () -> "refused " + d.command() + ": " + r);
                state = ((ReduceResult.Reduced) r).state();
                memories.put(p, memories.get(p).afterDecision(d));
                for (Event e : ((ReduceResult.Reduced) r).events()) {
                    for (PlayerId q : List.of(Games.P1, Games.P2)) {
                        memories.put(q, memories.get(q).afterEvent(EventRedactor.redact(e, q)));
                    }
                }
                commands++;
                acted = true;
                break;
            }
            if (!acted) {
                break;
            }
        }
        return commands;
    }

    @Test
    void tacticalBotPlaysWholeGamesWithoutRejections() {
        for (long seed : new long[] {41, 42}) {
            Map<PlayerId, Bot> bots = Map.of(
                    Games.P1, new TacticalBot(Games.P1, Games.CATALOG, PolicyProfile.DEFAULT, seed, new TacticalBot.Budget(2, 120, 3, 2)),
                    Games.P2, new ReflexBot(Games.P2, Games.CATALOG, PolicyProfile.DEFAULT, seed));
            assertTrue(play(bots, seed) > 40);
        }
    }

    @Test
    void stanceIsCommittedForTheWholeOrder() {
        Games.Position pos = Games.playUntil(7, false, s -> Games.topIs(s, Frame.MobilizeFrame.class));
        Frame.MobilizeFrame frame = (Frame.MobilizeFrame) pos.state().flow().stack().get(0);
        PlayerId actor = frame.order().owner();
        TacticalBot bot = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 7, new TacticalBot.Budget(2, 120, 3, 2));
        SeatInput in = pos.inputFor(actor);
        Decision first = bot.decide(in, pos.memories().get(actor));
        assertTrue(first.provider().startsWith("tactician.mobilize["), first.provider());
        assertTrue(bot.stanceFor(frame.order()).isPresent());
        assertTrue(in.legal().contains(first.command()));
        // The same input decides the same way: deterministic given the seed.
        Decision again = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 7, new TacticalBot.Budget(2, 120, 3, 2))
                .decide(in, pos.memories().get(actor));
        assertEquals(first.command(), again.command());
    }

    @Test
    void aggregateUsesTheLowerQuartileForDefensiveTemperaments() {
        double[] samples = {1, 2, 3, 4, Double.NaN};
        assertEquals(2.5, TacticalBot.aggregate(samples, Temperament.BALANCED), 1e-9);
        assertEquals(2.0, TacticalBot.aggregate(samples, Temperament.DEFENSIVE), 1e-9);
        assertTrue(Double.isNaN(TacticalBot.aggregate(new double[] {Double.NaN}, Temperament.BALANCED)));
    }
}
