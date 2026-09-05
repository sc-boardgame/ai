import engine.Engine;
import engine.EngineImpl;
import engine.ReduceResult;
import engine.catalog.CatalogFixtures;
import engine.command.Command;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import scboardgame.server.bootstrap.Bootstrap;
import java.util.*;

/**
 * In-process random self-play benchmark: how fast can the engine be driven for simulations?
 * See README.md next to this file; compiled against the server install distribution.
 */
public class Bench {
    public static void main(String[] a) {
        int games = a.length > 0 ? Integer.parseInt(a[0]) : 5;
        boolean broodWar = a.length > 1 && a[1].equals("bw");
        Engine engine = new EngineImpl(CatalogFixtures.m1Stub());
        Random rnd = new Random(42);
        long reduceNs = 0, legalNs = 0; long reduces = 0, legals = 0, legalTotal = 0; int finished = 0; long rounds = 0;
        long t0 = System.nanoTime();
        for (int g = 0; g < games; g++) {
            List<PlayerId> seats = List.of(new PlayerId("player1"), new PlayerId("player2"));
            var prov = broodWar
                ? Bootstrap.fromConfig(seats, new engine.state.Ruleset(true, org.pcollections.HashTreePSet.empty()), 1000 + g)
                : Bootstrap.twoPlayerBaseGame(1000 + g);
            GameState state = prov.state();
            int steps = 0; int idle = 0;
            while (steps < 20000) {
                boolean acted = false;
                for (PlayerId p : seats) {
                    long l0 = System.nanoTime();
                    List<Command> legal = engine.legalCommands(state, p);
                    legalNs += System.nanoTime() - l0; legals++; legalTotal += legal.size();
                    if (legal.isEmpty()) continue;
                    // avoid self-destruction and undo loops so games progress
                    List<Command> filtered = legal.stream().filter(c -> {
                        String k = c.getClass().getSimpleName();
                        return !(k.startsWith("Destroy") || k.startsWith("Unpair") || k.startsWith("Unassign") || k.startsWith("Unplace"));
                    }).toList();
                    if (filtered.isEmpty()) filtered = legal;
                    Command c = filtered.get(rnd.nextInt(filtered.size()));
                    long r0 = System.nanoTime();
                    ReduceResult res = engine.reduce(state, c);
                    reduceNs += System.nanoTime() - r0; reduces++;
                    if (res instanceof ReduceResult.Reduced red) { state = red.state(); for (var e : red.events()) if (e.getClass().getSimpleName().equals("PlanningPhaseBegan")) rounds++; }
                    else { System.out.println("REJECTED offered command: " + res); }
                    acted = true; steps++;
                    break;
                }
                if (!state.flow().stack().isEmpty() && state.flow().stack().get(0) instanceof Frame.GameOverFrame) { finished++; break; }
                if (!acted) { idle++; if (idle > 2) { System.out.println("STUCK game " + g + " at step " + steps + " top=" + state.flow().stack().get(0)); for (var ec : state.eventCards().entrySet()) if (!(ec.getValue().location() instanceof engine.state.EventCardLocation.Discarded)) System.out.println("   eventcard " + ec.getKey() + " @ " + ec.getValue().location()); for (var pl : state.players().values()) System.out.println("   player " + pl.id() + " eliminated=" + pl.eliminated() + " hand=" + pl.hand().size() + " drawPile=" + pl.combatCardDrawPile().size() + " discard=" + pl.discardPile().size()); break; } } else idle = 0;
            }
            System.out.printf("game %d: %d commands, top=%s%n", g, steps, state.flow().stack().get(0).getClass().getSimpleName());
        }
        double secs = (System.nanoTime() - t0) / 1e9;
        System.out.printf("games=%d finished=%d rounds=%d commands=%d in %.1fs => %.0f reduce/s (avg %.1f us), legalCommands calls=%d (avg %.1f us, avg size %.1f)%n",
            games, finished, rounds, reduces, secs, reduces / secs, reduceNs / 1e3 / reduces, legals, legalNs / 1e3 / legals, (double) legalTotal / legals);
    }
}
