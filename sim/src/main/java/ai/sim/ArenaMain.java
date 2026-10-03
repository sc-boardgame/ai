package ai.sim;

import ai.brain.profile.Doctrine;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import java.util.List;
import java.util.Map;

/**
 * Command line: {@code arena [games] [a] [b] [--bw] [--players N] [--seed S] [--stalls] [--games] [--journal] [--board] [--strict]} where
 * {@code a}/{@code b} name a bot: {@code random}, {@code reflex}, {@code easy}, {@code tactical},
 * {@code tactical:<samples>[:<battle>[:<planning>]]}, {@code hard}, {@code hard-seat} (the Hard seat with a null strategist), {@code commander}, or
 * {@code reflex:<DOCTRINE>:<TEMPERAMENT>}.
 *
 * <p>{@code --strict} is for CI: the exit status is 1 when any game stalled, threw inside the
 * engine, hit the step cap, or had a command refused, and 0 otherwise. Win rates never fail it.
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
        boolean journal = false;
        boolean board = false;
        boolean strict = false;
        int positional = 0;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--bw" -> broodWar = true;
                case "--players" -> players = Integer.parseInt(args[++i]);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--stalls" -> showStalls = true;
                case "--games" -> perGame = true;
                case "--journal" -> journal = true;
                case "--board" -> board = true;
                case "--strict" -> strict = true;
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
        if (board) {
            Arena arena = new Arena();
            Arena.Config config = Arena.Config.of(players, seed, broodWar);
            Arena.BotFactory fa = factory(a);
            Arena.BotFactory fb = factory(b);
            GameRecord r = arena.play(config, seat -> seat.leader().equals("player1") ? fa : fb, (round, state) -> {
                System.out.println("=== round " + round);
                System.out.print(ai.brain.board.BoardText.render(
                        new ai.brain.board.Board(arena.engine().viewFor(state, config.seats().get(0)), arena.catalog())));
            });
            System.out.println("=== end: " + r.outcome() + " winners=" + r.winners() + " cp=" + r.conquestPoints());
            return;
        }
        Ladder.Result result = new Ladder(new Arena()).run(factory(a), factory(b), games, seed, broodWar, players);
        System.out.println(result.summary());
        Map<String, Integer> stalls = new java.util.TreeMap<>();
        for (GameRecord r : result.records()) {
            if (perGame) {
                StringBuilder seats = new StringBuilder();
                r.seats().forEach(seat -> seats.append(seat.leader()).append('=').append(r.botNames().get(seat))
                        .append('(').append(r.conquestPoints().get(seat)).append("cp) "));
                System.out.println(String.format("seed=%d %s rounds=%d commands=%d winners=%s by=%s %s",
                        r.seed(), r.outcome(), r.rounds(), r.commands(),
                        r.winners().stream().map(engine.state.PlayerId::leader).sorted().toList(),
                        r.resolution().map(v -> v.kind().name()).orElse("-"), seats.toString().trim()));
            }
            r.stallFrame().ifPresent(f -> stalls.merge(f.replaceAll("\\[.*", ""), 1, Integer::sum));
            for (GameRecord.RejectionRecord rej : r.rejections()) {
                System.out.println("REJECTED seed=" + r.seed() + " seat=" + rej.seat().leader() + " " + rej.command()
                        + " -> " + rej.rejection());
            }
            if (journal) {
                for (ai.brain.journal.DecisionRecord d : r.journal()) {
                    System.out.println(String.format("  #%d r%d %s %s %s%s -> %s", d.seq(), d.round(), d.seat().leader(),
                            d.cluster(), d.provider(), d.playInstance().map(i -> " [" + i + "]").orElse(""), d.command()));
                }
            }
            if (showStalls) {
                r.stallFrame().ifPresent(f -> System.out.println("STALL seed=" + r.seed() + " " + f));
            }
        }
        stalls.forEach((frame, n) -> System.out.println("stalls in " + frame + ": " + n));
        if (strict) {
            List<String> defects = defects(result.records());
            defects.forEach(d -> System.out.println("DEFECT " + d));
            if (!defects.isEmpty()) {
                System.out.println("FAILED: " + defects.size() + " of " + result.records().size() + " games hit a defect");
                System.exit(1);
            }
        }
    }

    /**
     * One line per game that did not finish cleanly: an engine stall or exception, the step cap (a
     * loop), or a refused command. Each names the seed, which replays the game exactly.
     */
    static List<String> defects(List<GameRecord> records) {
        List<String> defects = new java.util.ArrayList<>();
        for (GameRecord r : records) {
            String where = "seed=" + r.seed() + " players=" + r.seats().size() + " broodWar=" + r.ruleset().broodWar()
                    + " bots=" + r.botNames().values();
            if (!r.finished()) {
                defects.add(where + " " + r.outcome() + " after " + r.commands() + " commands"
                        + r.stallFrame().map(f -> ": " + f).orElse(""));
            }
            if (!r.rejections().isEmpty()) {
                GameRecord.RejectionRecord first = r.rejections().get(0);
                defects.add(where + " REJECTED " + r.rejections().size() + " command(s), first: "
                        + first.command() + " -> " + first.rejection());
            }
        }
        return defects;
    }

    public static Arena.BotFactory factory(String spec) {
        if (spec.equals("random")) {
            return RandomBot.FACTORY;
        }
        if (spec.equals("easy")) {
            return ReflexFactory.withProfile("easy", PolicyProfile.EASY);
        }
        if (spec.equals("reflex")) {
            return ReflexFactory.standard();
        }
        if (spec.equals("tactical")) {
            return TacticalFactory.standard();
        }
        if (spec.equals("hard")) {
            return TacticalFactory.withBudget("hard", PolicyProfile.DEFAULT, ai.tactician.TacticalBot.Budget.HARD);
        }
        if (spec.equals("hard-seat")) {
            return HardFactory.withoutStrategist(engine.catalog.CatalogFixtures.m1Stub());
        }
        if (spec.equals("commander")) {
            return TacticalFactory.withBudget("commander", PolicyProfile.DEFAULT, ai.tactician.TacticalBot.Budget.COMMANDER);
        }
        if (spec.equals("tactical-nobattle")) {
            return TacticalFactory.withBudget(spec, PolicyProfile.DEFAULT, ai.tactician.TacticalBot.Budget.REFLEX_BATTLES);
        }
        if (spec.startsWith("tactical:")) {
            String[] parts = spec.substring("tactical:".length()).split(":");
            int samples = Integer.parseInt(parts[0]);
            int battleSamples = parts.length > 1 ? Integer.parseInt(parts[1]) : 4;
            int planningSamples = parts.length > 2 ? Integer.parseInt(parts[2]) : 2;
            return TacticalFactory.withBudget(spec, PolicyProfile.DEFAULT,
                    new ai.tactician.TacticalBot.Budget(samples, 200, 5, battleSamples, 3, planningSamples, 0, 3, 2));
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
