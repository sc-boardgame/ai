package ai.brain.board;

import engine.query.UnitQuery;
import engine.query.WinQuery;
import engine.state.PlayerId;

/**
 * Whether it is worth asking if a seat should give up. It only rules out what is plainly too early
 * or not bad enough; whether the game is lost is for the strategist to judge.
 */
public final class LostCause {

    /** Most games last five to nine rounds. The Event deck's stage says less: a game can end in Stage I. */
    private static final int MIDDLE_OF_THE_GAME = 4;

    private LostCause() {
    }

    /**
     * From the middle of the game on, against an opponent who has twice our army and at least as many
     * bases, or is ahead by half the points that win. Never with a teammate still in the game.
     */
    public static boolean suspected(Board b) {
        PlayerId me = b.me();
        if (b.state().flow().round() < MIDDLE_OF_THE_GAME || WinQuery.isOut(b.state(), me)
                || b.teammate(me).filter(mate -> !WinQuery.isOut(b.state(), mate)).isPresent()) {
            return false;
        }
        return b.opponents().stream().anyMatch(other -> stronger(b, other) || b.wonByPoints()
                && 2 * (b.conquestPoints(other) - b.conquestPoints(me)) >= WinQuery.normalVictoryThreshold(b.state(), b.catalog(), other));
    }

    private static boolean stronger(Board b, PlayerId other) {
        return army(b, other) >= 2 * army(b, b.me()) && b.basesOf(other).size() >= b.basesOf(b.me()).size();
    }

    private static double army(Board b, PlayerId player) {
        return b.state().units().values().stream().filter(u -> UnitQuery.controllerOf(u).equals(player))
                .mapToDouble(u -> b.strength(u.id())).sum();
    }
}
