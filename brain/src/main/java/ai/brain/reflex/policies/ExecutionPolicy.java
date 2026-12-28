package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.plan.SpecialOrderBudget;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.query.ScenarioQuery;
import engine.state.OrderType;
import engine.state.PlanetId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The Execution phase's own choices ({@code EXEC-BG-030}, {@code EXEC-BG-050}): which of our
 * top-of-stack orders to reveal (we know their types from {@code SeatMemory}), and whether to
 * execute the revealed order or take the Event-card option.
 */
public final class ExecutionPolicy implements Policy {

    public static final String NAME = "reflex.execution";

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case EXECUTION_REVEAL -> reveal(s);
            case EXECUTION_EXECUTE_OR_EVENT -> executeOrEvent(s);
            default -> Optional.empty();
        };
    }

    private Optional<Decision> reveal(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.RevealOrder c : s.offered(Command.RevealOrder.class)) {
            List<PlacedOrder> ours = s.memory().ownOrdersOn(c.planet());
            // The top-most of our tokens on that planet is the one that will be revealed.
            OrderType type = ours.isEmpty() ? OrderType.BUILD : ours.get(ours.size() - 1).type();
            boolean special = !ours.isEmpty() && ours.get(ours.size() - 1).special();
            double value = ScenarioQuery.isUnplayedOvermind(b.state(), b.me()) ? overmindsValue(b, c.planet()) : revealValue(b, c.planet(), type);
            if (ours.size() > 1) {
                value += 0.5; // our own token waits below: revealing this one brings it closer (EXEC-BG-030)
            }
            if (type == OrderType.MOBILIZE && attackWaitsForBuild(b, s.memory(), c.planet())) {
                value = Math.min(value, 2.5);
            }
            if (special && !SpecialOrderBudget.executable(b, c.planet())) {
                // SPO-BW-035: the pool has no room, so this token can only buy an Event card.
                // Reveal the orders that still do something first.
                value = Math.min(value, 0.5);
            }
            candidates.add(new Candidate(c, value));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    /** {@code SCEN-BW-570}: his Mobilize goes to Dylar IV as soon as somebody on Torus can win there, else to Torus to get there. */
    private static double overmindsValue(Board b, PlanetId planet) {
        boolean ready = !b.unitsOf(b.me(), ScenarioQuery.TORUS).isEmpty();
        return planet.equals(ScenarioQuery.DYLAR_IV) ? (ready ? 6 : 1) : planet.equals(ScenarioQuery.TORUS) ? 5 : 4;
    }

    /**
     * An attack — a Mobilize onto a planet where the enemy stands and we have nothing — that one of
     * our own Builds still waiting this round could strengthen: a Build on an adjacent base planet can put
     * units there and a transport on the route between ({@code BLD-BG-020}, {@code MOB-BG-040}/{@code
     * 070}), and the Mobilize brings whatever is in reach when it executes. Revealed first, it goes
     * in with what happens to be next door; revealed after those Builds, with what they added
     * (ui-browser#89). Only our top-of-stack tokens are revealable ({@code EXEC-BG-030}), so the
     * attack is deferred, never lost: once the Builds have run it ranks as an attack again.
     */
    static boolean attackWaitsForBuild(Board b, SeatMemory memory, PlanetId target) {
        if (b.enemyUnitsOn(target).isEmpty() || !b.unitsOf(b.me(), target).isEmpty()) {
            return false;
        }
        Set<PlanetId> adjacent = b.adjacent(target);
        return memory.ownOrders().stream()
                .anyMatch(o -> o.type() == OrderType.BUILD && adjacent.contains(o.planet())
                        && b.baseOf(b.me(), o.planet()).isPresent());
    }

    static double revealValue(Board b, PlanetId planet, OrderType type) {
        boolean base = b.baseOf(b.me(), planet).isPresent();
        int own = b.unitsOf(b.me(), planet).size();
        int enemy = b.enemyUnitsOn(planet).size();
        return switch (type) {
            // Reinforce/found first so later orders on the same planet find units and bases.
            case MOBILIZE -> own > 0 || !b.transportRoutesOf(b.me(), planet).isEmpty() ? 5 + (enemy > 0 ? 1 : 0) : 1;
            case BUILD -> base ? 4 : (own > 0 ? 4.5 : 0.5);
            case RESEARCH -> base ? 3 : 0.5;
            case STAR -> 3;
        };
    }

    /**
     * Double Time before an order that has to be paid for, when too few workers are left for it:
     * {@code purchases} is how many it is meant to make, each at least one worker.
     */
    public static boolean worthDoubleTime(Board b, OrderType type, PlanetId planet, int purchases) {
        return type != OrderType.MOBILIZE && revealValue(b, planet, type) >= 3 && b.workersAtWork() >= 2
                && b.mine().workerPool().available() < Math.max(2, purchases);
    }

    /**
     * Execute when the order can do something; take the Event card when a Build has no workers to
     * spend or the temperament prefers cards over a weak order. A gold order the pool cannot take is
     * executed through Desperate Measures when we hold it.
     */
    private Optional<Decision> executeOrEvent(Situation s) {
        Board b = s.board();
        List<Command.ExecuteOrder> executes = s.offered(Command.ExecuteOrder.class);
        List<Command.TakeEventCardOption> events = s.offered(Command.TakeEventCardOption.class);
        Optional<Command.UseDoubleTime> doubleTime = s.offered(Command.UseDoubleTime.class).stream().findFirst();
        if (doubleTime.isPresent() && s.memory().revealed().filter(o -> worthDoubleTime(b, o.type(), o.planet(), 0)).isPresent()) {
            return Optional.of(s.decide(doubleTime.get(), NAME));
        }
        if (executes.isEmpty()) {
            // EXEC-BW-055: a gold order the full Special Order Pool would forfeit; Desperate Measures
            // (BW11) executes it anyway, which is what the card is for. With room in the pool the card
            // is kept and the order executed the ordinary way.
            Optional<Command.UseDesperateMeasures> desperate =
                    s.offered(Command.UseDesperateMeasures.class).stream().findFirst();
            if (desperate.isPresent()) {
                return Optional.of(s.decide(desperate.get(), NAME));
            }
            // VAR-BW-170: with Disposable Special Orders the order is worth its token wherever it does something.
            Optional<Command.ExecuteOrderRemovingToken> spend =
                    s.offered(Command.ExecuteOrderRemovingToken.class).stream().findFirst();
            boolean useful = spend.isPresent() && s.memory().revealed()
                    .map(o -> revealValue(b, o.planet(), o.type()) >= 3).orElse(true);
            if (useful) {
                return Optional.of(s.decide(spend.get(), NAME));
            }
            return events.isEmpty() ? Optional.empty() : Optional.of(s.decide(events.get(0), NAME));
        }
        // The view blanks every order, so the revealed token's planet comes from our own memory of the
        // RevealOrder we submitted; without it the order's own type still says what it can do.
        Optional<PlanetId> planet = s.memory().revealed().map(PlacedOrder::planet);
        List<Candidate> candidates = new ArrayList<>();
        for (Command.ExecuteOrder e : executes) {
            OrderType effective = e.starEffectiveType().orElse(e.order().type());
            double score = planet.map(p -> revealValue(b, p, effective)).orElse(3.0) + 2;
            // A Build with nothing to pay with — no worker to send to a Resource card (RES-BG-050)
            // and no resource token to discard in a worker's place (RES-BW-105) — can buy nothing.
            int tokens = b.mine().resourceTokens().values().stream().mapToInt(Integer::intValue).sum();
            if (effective == OrderType.BUILD && b.mine().workerPool().available() == 0 && tokens == 0) {
                score -= 4;
            }
            candidates.add(new Candidate(e, score));
        }
        for (Command.TakeEventCardOption ev : events) {
            candidates.add(new Candidate(ev, 1.5 + s.profile().temperament().eventCardPreference() * 4));
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }
}
