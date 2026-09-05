package ai.sim.position;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.playbook.PlaybookOrderPlanner;
import ai.sim.Arena;
import ai.sim.GameRecord;
import ai.sim.ReflexFactory;
import ai.tactician.TacticalBot;
import engine.state.PlayerId;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** Runs every position under {@code positions/} (listed in {@code positions/index.txt}). */
class PositionSuiteTest {

    static List<Position> load() throws IOException {
        List<Position> out = new ArrayList<>();
        try (InputStream index = PositionSuiteTest.class.getResourceAsStream("/positions/index.txt")) {
            for (String line : new String(index.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                try (InputStream in = PositionSuiteTest.class.getResourceAsStream("/positions/" + line.trim())) {
                    out.add(Position.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                }
            }
        }
        return out;
    }

    static void check(Position position) {
        Games.Position pos = Games.playUntil(position.seed(), position.broodWar(), position.stop(), position.stopAt());
        PlayerId seat = position.seat().equals("actor") ? pos.whoMayAct() : new PlayerId(position.seat());
        Bot bot = switch (position.bot()) {
            case "tactical" -> new TacticalBot(seat, Games.CATALOG, PolicyProfile.DEFAULT, position.seed(),
                    new TacticalBot.Budget(2, 120, 3, 2, 2, 1));
            default -> new ReflexBot(seat, Games.CATALOG, PolicyProfile.DEFAULT, position.seed(), new PlaybookOrderPlanner());
        };
        SeatInput in = pos.inputFor(seat);
        Decision d = bot.decide(in, pos.memories().get(seat));
        assertTrue(position.expect().matches(d.command(), d.provider(), d.playInstance()),
                () -> position.name() + ": got " + d.provider() + " " + d.command() + " " + d.playInstance());
    }

    @TestFactory
    List<DynamicTest> positions() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (Position p : load()) {
            tests.add(DynamicTest.dynamicTest(p.name(), () -> check(p)));
        }
        assertTrue(tests.size() >= 3);
        return tests;
    }

    @Test
    void exportedPositionsReplay() {
        GameRecord game = new Arena().play(Arena.Config.twoPlayer(17, false), ReflexFactory.standard());
        var placement = game.journal().stream().filter(d -> d.command().startsWith("PlaceOrder")).findFirst().orElseThrow();
        Position exported = PositionExporter.export(game, placement, "exported placement", "reflex");
        Position reloaded = Position.fromJson(exported.toJson());
        check(reloaded);
    }
}
