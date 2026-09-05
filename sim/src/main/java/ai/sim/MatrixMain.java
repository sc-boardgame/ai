package ai.sim;

import ai.brain.profile.Doctrine;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;

/**
 * The doctrine × doctrine matrix of docs/architecture.md §5.8: every doctrine pairing over the same
 * seeds with reflex bots, printed as a Markdown table of row-doctrine win rates. A doctrine that
 * never wins at its tier is degenerate and gets retuned or removed. Usage: {@code matrix [games]}.
 */
public final class MatrixMain {

    private MatrixMain() {
    }

    public static void main(String[] args) {
        int games = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        Ladder ladder = new Ladder(new Arena());
        Doctrine[] doctrines = Doctrine.values();
        StringBuilder out = new StringBuilder("| row wins vs → |");
        for (Doctrine d : doctrines) {
            out.append(' ').append(d).append(" |");
        }
        out.append("\n|---|");
        for (int i = 0; i < doctrines.length; i++) {
            out.append("---|");
        }
        out.append('\n');
        for (Doctrine a : doctrines) {
            out.append("| ").append(a).append(" |");
            for (Doctrine b : doctrines) {
                Ladder.Result r = ladder.run(factory(a), factory(b), games, 51_000, false, 2);
                out.append(String.format(" %.0f%% |", r.winRateA() * 100));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    private static Arena.BotFactory factory(Doctrine d) {
        return ReflexFactory.withProfile("reflex:" + d, new PolicyProfile(d, Temperament.BALANCED, PolicyProfile.DEFAULT.temperature()));
    }
}
