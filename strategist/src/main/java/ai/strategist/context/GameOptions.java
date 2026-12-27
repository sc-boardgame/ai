package ai.strategist.context;

import ai.brain.board.Board;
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

    private static Optional<String> text(Board b, Variant variant) {
        return Optional.ofNullable(switch (variant) {
            case GALACTIC_CONQUEST -> "Nobody gains conquest points and there is no Special or End-game Victory. You win only by "
                    + "eliminating everybody else: destroy their units and bases, and keep yours.";
            case SURVIVAL -> "Nobody gains conquest points. You win only as the last player in the game. A player without a base is "
                    + "out at once, and a destroyed base can never be built again, so guard yours and go for theirs. An area's "
                    + "conquest points pay that many resource tokens of your choice each round instead.";
            case TEAM_PLAY -> "Teams of two win together. " + b.teammate(b.me()).map(PlayerId::leader).orElse("Nobody")
                    + " is your teammate: you may not attack him or enter an area where he has units or a base, and his conquest "
                    + "points and yours count together. Help him, and fight the other teams.";
            case LARGER_GALAXY -> "There is no Special Victory in this game.";
            case DISPOSABLE_SPECIAL_ORDERS -> "A special order may be executed even when the Special Order Pool has no room; its "
                    + "token is then gone for the rest of the game.";
            case NO_LEADERSHIP_CARDS -> "Nobody chooses Leadership cards; everybody can win by his Special Victory.";
            case RANDOMIZED_FACTIONS, MORE_STARTING_PLANET_TOKENS, SCENARIO -> null;
        });
    }
}
