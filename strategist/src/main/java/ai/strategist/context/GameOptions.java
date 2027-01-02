package ai.strategist.context;

import ai.brain.board.Board;
import engine.catalog.Faction;
import engine.catalog.Race;
import engine.query.ComponentLimitQuery;
import engine.state.PlayerId;
import engine.state.Variant;
import java.util.Optional;

/**
 * What the optional rules of this game ({@code VAR-*}) change for a plan, as text at the head of the
 * player panels. Setup-only options are left out once they have done their work: the board shows them.
 */
final class GameOptions {

    private GameOptions() {
    }

    static String describe(Board b) {
        StringBuilder out = new StringBuilder();
        for (Variant variant : Variant.values()) {
            if (b.state().ruleset().variants().contains(variant)) {
                text(b, variant).ifPresent(t -> out.append(out.isEmpty() ? "Special rules of this game, they overrule the rules above:\n" : "")
                        .append("- ").append(t).append('\n'));
            }
        }
        return out.toString();
    }

    private static final String NOT_NORMAL = "This game is a scenario, nobody wins it by the normal ways. ";

    /** Whoever plays a second faction's pieces in Eye of the Storm places its orders too ({@code SCEN-BW-340}). */
    static int ordersPerRound(Board b) {
        return b.ordersPerRound();
    }

    private static boolean seekers(Board b) {
        return b.faction(b.me()) == Faction.KERRIGAN || b.faction(b.me()) == Faction.TASSADAR;
    }

    private static int basesLeft(Board b) {
        return ComponentLimitQuery.baseComponentLimit(b.state(), b.catalog(), b.mine())
                - ComponentLimitQuery.basesInPlay(b.state(), b.me());
    }

    private static String teams(Board b) {
        return b.teammate(b.me()).map(mate -> mate.leader() + " is your teammate: you may not attack him or enter an area where he "
                + "has units or a base. ").orElse("");
    }

    private static Optional<String> text(Board b, Variant variant) {
        return Optional.ofNullable(switch (variant) {
            case GALACTIC_CONQUEST -> "Nobody gains conquest points and there is no Special or End-game Victory. You win only by "
                    + "eliminating everybody else: destroy their units and bases, and keep yours.";
            case SURVIVAL -> "Nobody gains conquest points. You win only as the last player in the game. A player without a base is "
                    + "out at once, and a destroyed base can never be built again, so guard yours and go for theirs. An area's "
                    + "conquest points pay that many resource tokens of your choice each round instead. You can build "
                    + basesLeft(b) + " more bases in this game. You can build transports on a planet without a base of yours if you "
                    + "control an area there.";
            case FASTER_SURVIVAL -> "Every player has only three bases for the entire game, the first one included. Build them where "
                    + "you can hold them.";
            case TEAM_PLAY -> "Teams of two win together. " + b.teammate(b.me()).map(PlayerId::leader).orElse("Nobody")
                    + " is your teammate: you may not attack him or enter an area where he has units or a base, and his conquest "
                    + "points and yours count together. Help him, and fight the other teams."
                    + (b.state().ruleset().broodWar() ? "" : " Your team may not build a base in every area of a planet.");
            case LARGER_GALAXY -> "There is no Special Victory in this game.";
            case DISPOSABLE_SPECIAL_ORDERS -> "A special order may be executed even when the Special Order Pool has no room; its "
                    + "token is then gone for the rest of the game.";
            case NO_LEADERSHIP_CARDS -> "Nobody chooses Leadership cards; everybody can win by his Special Victory.";
            case QUEST_FOR_URAJ_AND_KHALIS -> NOT_NORMAL + teams(b) + (seekers(b)
                    ? "Your team wins when both crystals (URAJ_CRYSTAL, KHALIS_CRYSTAL) are in areas with a base of your team on "
                    + "antiga_prime or tarsonis; you gain no conquest points. You lose when both heroes, Kerrigan and Zeratul, are "
                    + "destroyed, so do not risk them, or when the others reach 20 conquest points together. "
                    : "Your team wins with 20 conquest points together, or when both heroes, Kerrigan and Zeratul, are destroyed. The "
                    + "others win when both crystals (URAJ_CRYSTAL, KHALIS_CRYSTAL) are in areas with a base of theirs on antiga_prime "
                    + "or tarsonis, so guard the crystals. ")
                    + "A crystal lying in an area you control is picked up by a unit there during any Mobilize order of yours, and then "
                    + "moves with that unit; it drops where the unit is destroyed.";
            case EYE_OF_THE_STORM -> NOT_NORMAL + teams(b) + (ordersPerRound(b) == 4 ? "" : "You also play the pieces of the faction left "
                    + "out: you place two orders at a time, " + ordersPerRound(b) + " in a round, so plan that many. ") + (b.faction(b.me()).race() == Race.ZERG
                    ? "Your side wins if no Terran or Protoss unit stands in the area of the Overmind token at the start of a Regrouping "
                    + "Phase until round 7 is over. Guard that area every round. "
                    : "Your side wins at once when a unit of yours stands in the area of the Overmind token at the start of a Regrouping "
                    + "Phase; after round 7 the Zerg have won. Move towards it from the first round. ")
                    + "Nobody gains conquest points: an area's points pay that many resource tokens instead.";
            case DESPERATE_ALLIANCE -> NOT_NORMAL + (b.faction(b.me()) == Faction.RAYNOR
                    ? "You win by surviving 5 rounds. You lose at once when your base on dylar_iv or the hero Jim Raynor is destroyed. "
                    + "A special Research order may also buy a Bunkers card back into your hand for 1 gas; Bunkers work where you have a "
                    + "base or a guard token. "
                    : "You win when the Terran base on dylar_iv or the hero Jim Raynor is destroyed. After round 5 you have lost, so "
                    + "attack early and with everything. ")
                    + "From antiga_prime only the conquest point area of dylar_iv can be entered until you control it (the bridge). Nobody "
                    + "gains conquest points: an area's points pay that many resource tokens instead. Instead of an Event card you draw "
                    + "two Combat cards.";
            case TRUMP_CARD -> NOT_NORMAL + switch (b.faction(b.me())) {
                case MENGSK -> "You win with 12 conquest points, or once two \"The End Draws Near\" have been played. You lose at once when "
                        + "your base on dylar_iv is destroyed or a Zerg unit moves to dylar_iv, and also when every base of the Overmind is "
                        + "destroyed. ";
                case RAYNOR -> "You win when the Terran base on dylar_iv is destroyed or a Zerg unit moves to dylar_iv. The Zerg go there "
                        + "only once your hero has brought the PSI_EMITTER to dylar_iv: moving him to any area of it is enough. Then they "
                        + "go to torus in one round and to dylar_iv in the next. You decide for the Overmind on his turns, but you "
                        + "may not enter an area with his units or bases. Without conquest points for you, hurry: Arcturus Mengsk "
                        + "wins with 12, and Aldaris when every base of the Overmind is destroyed. ";
                default -> "You win when every base of the Overmind is destroyed, wherever it is. A base of his can only be destroyed while no "
                        + "unit of his is left anywhere on its planet. You may not place orders on dylar_iv and gain no conquest points. "
                        + "Hurry: Arcturus Mengsk wins with 12 of them, and Jim Raynor when the Terran base on dylar_iv is destroyed or "
                        + "a Zerg unit moves there. ";
            } + "unplayed_overmind is a Zerg force nobody plays: before each Planning Phase it builds on every planet where it has a base, "
                    + "and once the PSI_EMITTER is on dylar_iv it also moves to torus or dylar_iv, destroying whoever stands in "
                    + "the area it enters. It draws no Event cards, never retreats and defends with two Combat cards more than it has units.";
            case RANDOMIZED_FACTIONS, MORE_STARTING_PLANET_TOKENS, UNDO, AI_FACTIONS_LAST, TEAMS_CHOOSE_FACTIONS -> null;
        });
    }
}
