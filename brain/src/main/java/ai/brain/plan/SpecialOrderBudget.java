package ai.brain.plan;

import ai.brain.board.Board;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatMemory;
import engine.catalog.EventCardEffect;
import engine.command.Command;
import engine.query.VariantQuery;
import engine.state.PlanetId;

/**
 * Brood War's Special Order Pool as a planning budget ({@code SPO-BW-025}, {@code SPO-BW-035},
 * {@code SPO-BW-037}).
 *
 * <p>Under Brood War a gold token may be <em>placed</em> freely, but it may only be
 * <em>executed</em> while the owner's Special Order Pool still has room — one slot for each
 * R&amp;D module — or on a planet where he controls a strategic area. With no room the revealed token can do nothing but buy an Event card
 * ({@code EXEC-BG-050}), which is how a Build-below-Mobilize expansion turns into two Event-card
 * draws and no base. Nobody owns an R&amp;D module in the opening round, so an unbudgeted planner
 * throws its whole first round away.
 *
 * <p>This is the one place that knows what a gold token is worth at placement time; both order
 * planners and the reveal order of {@code ExecutionPolicy} read it.
 */
public final class SpecialOrderBudget {

    /** A gold token we can execute: its extra capabilities ({@code SPO-BG-040}) are a small plus. */
    public static final double USEFUL = 1;

    /**
     * A gold token on a planet where we control a strategic area: {@code SPO-BW-037} already treats
     * every token we execute there as special, so spending a gold one buys nothing.
     */
    public static final double REDUNDANT = -1;

    /** A gold token we could not execute if we revealed it: an order slot traded for an Event card. */
    public static final double DEAD = -10;

    /** Disposable Special Orders ({@code VAR-BW-170}): it works, but only once, so only as a tiebreak. */
    public static final double SPENT = 0.3;

    private SpecialOrderBudget() {
    }

    /**
     * {@code SPO-BW-035}: whether a gold token revealed on {@code planet} could be executed right
     * now. Always true under the base game, where {@code SPO-BG-020} instead gates placement on the
     * R&amp;D modules built — the engine simply does not offer a special placement we may not make.
     */
    public static boolean executable(Board b, PlanetId planet) {
        return !b.broodWar()
                || b.controlsStrategicAreaOn(b.me(), planet)
                || b.specialOrderPoolRoom() > 0
                || b.hasInPlay(EventCardEffect.ExecutesRevealedSpecialOrderOutsidePool.class)
                || VariantQuery.allowsDisposableSpecialOrders(b.state());
    }

    /**
     * How many more gold tokens we can expect to execute this round: the pool's room less the ones
     * we have already placed this round that will claim a slot. A special order executed on a
     * planet where we control a strategic area never enters the pool ({@code SPO-BW-037}), so it
     * does not spend the budget. A Desperate Measures card in play carries one more past the pool.
     */
    public static int roomLeft(Board b, SeatMemory memory) {
        int claimed = 0;
        for (PlacedOrder o : memory.ownOrders()) {
            if (o.special() && !b.controlsStrategicAreaOn(b.me(), o.planet())) {
                claimed++;
            }
        }
        int past = b.hasInPlay(EventCardEffect.ExecutesRevealedSpecialOrderOutsidePool.class) ? 1 : 0;
        return b.specialOrderPoolRoom() + past - claimed;
    }

    /**
     * What the gold flag on {@code c} is worth, as a score delta on the heuristic planner's scale:
     * {@link #USEFUL} for a token we can still execute, {@link #REDUNDANT} where a strategic area
     * already promotes our ordinary tokens, {@link #DEAD} for one the pool has no room for. Zero
     * for an ordinary token.
     */
    public static double placementAdjustment(Board b, SeatMemory memory, Command.PlaceOrder c) {
        if (!c.special()) {
            return 0;
        }
        if (!b.broodWar()) {
            return USEFUL;
        }
        if (b.controlsStrategicAreaOn(b.me(), c.planet())) {
            return REDUNDANT;
        }
        if (roomLeft(b, memory) > 0) {
            return USEFUL;
        }
        return VariantQuery.allowsDisposableSpecialOrders(b.state()) ? SPENT : DEAD;
    }
}
