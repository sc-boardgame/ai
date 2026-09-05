package ai.sim;

import ai.brain.profile.Doctrine;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import java.util.Map;

/**
 * Command line: {@code arena [games] [a] [b] [--bw] [--players N] [--seed S] [--stalls] [--games]} where
 * {@code a}/{@code b} name a bot: {@code random}, {@code reflex}, {@code easy}, or
 * {@code reflex:<DOCTRINE>:<TEMPERAMENT>}.
 */
public final class ArenaMain {

    private ArenaMain() {
    }

    public static void main(String[] args) {
        int games = 20;
        String a = "reflex";
        String b = "random";
        boolean broodWar = false;
        int players = 2;
        long seed = 1000;
        boolean showStalls = false;
        boolean perGame = false;
        int positional = 0;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--bw" -> broodWar = true;
                case "--players" -> players = Integer.parseInt(args[++i]);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--stalls" -> showStalls = true;
                case "--games" -> perGame = true;
                default -> {
                    switch (positional++) {
                        case 0 -> games = Integer.parseInt(args[i]);
                        case 1 -> a = args[i];
                        case 2 -> b = args[i];
                        default -> throw new IllegalArgumentException("unexpected argument " + args[i]);
                    }
                }
            }
        }
        Ladder.Result result = new Ladder(new Arena()).run(factory(a), factory(b), games, seed, broodWar, players);
        System.out.println(result.summary());
        Map<String, Integer> stalls = new java.util.TreeMap<>();
        for (GameRecord r : result.records()) {
            if (perGame) {
                System.out.println(String.format("seed=%d %s rounds=%d commands=%d winners=%s by=%s bots=%s",
                        r.seed(), r.outcome(), r.rounds(), r.commands(),
                        r.winners().stream().map(engine.state.PlayerId::leader).sorted().toList(),
                        r.resolution().map(v -> v.kind().name()).orElse("-"), r.botNames()));
            }
            r.stallFrame().ifPresent(f -> stalls.merge(f.replaceAll("\\[.*", ""), 1, Integer::sum));
            for (GameRecord.RejectionRecord rej : r.rejections()) {
                System.out.println("REJECTED seed=" + r.seed() + " seat=" + rej.seat().leader() + " " + rej.command()
                        + " -> " + rej.rejection());
            }
            if (showStalls) {
                r.stallFrame().ifPresent(f -> System.out.println("STALL seed=" + r.seed() + " " + f));
            }
        }
        stalls.forEach((frame, n) -> System.out.println("stalls in " + frame + ": " + n));
    }

    static Arena.BotFactory factory(String spec) {
        if (spec.equals("random")) {
            return RandomBot.FACTORY;
        }
        if (spec.equals("easy")) {
            return ReflexFactory.withProfile("easy", PolicyProfile.EASY);
        }
        if (spec.equals("reflex")) {
            return ReflexFactory.standard();
        }
        if (spec.startsWith("reflex:")) {
            String[] parts = spec.split(":");
            PolicyProfile p = new PolicyProfile(Doctrine.valueOf(parts[1]),
                    parts.length > 2 ? Temperament.valueOf(parts[2]) : Temperament.BALANCED,
                    PolicyProfile.DEFAULT.temperature());
            return ReflexFactory.withProfile(spec, p);
        }
        throw new IllegalArgumentException("unknown bot " + spec);
    }
}
