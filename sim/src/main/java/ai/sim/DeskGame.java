package ai.sim;

import ai.api.Usage;
import ai.strategist.PlanRequest;
import ai.strategist.llm.LlmRequest;
import ai.strategist.llm.LlmResult;
import ai.strategist.llm.LlmStrategist;
import ai.strategist.llm.LlmTransport;
import ai.strategist.llm.ModelPolicy;
import ai.strategist.llm.Provider;
import ai.strategist.client.InProcessStrategistClient;
import ai.strategist.client.StrategistClient;
import ai.strategist.context.ContextBuilder;
import ai.strategist.plan.Scheduler;
import ai.strategist.seat.PlanSeat;
import engine.catalog.Catalog;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A whole game whose planner answers by hand, for testing the AI without an API key:
 * {@code desk <directory> [seed] [opponent]}. Every request the strategist would send to the model is
 * written to the directory as {@code 01.system.txt} (only when it changes) and {@code 01.user.txt};
 * the game waits for the plan in {@code 01.answer.json}. Player 1 is the planned seat.
 */
public final class DeskGame {

    private DeskGame() {
    }

    public static void main(String[] args) {
        Path desk = Path.of(args[0]);
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 1;
        Arena.BotFactory opponent = ArenaMain.factory(args.length > 2 ? args[2] : "ai");
        Arena.BotFactory planned = new Arena.BotFactory() {
            @Override
            public ai.brain.seat.Bot create(engine.state.PlayerId seat, Catalog catalog, long gameSeed) {
                return new PlanSeat(seat, catalog, gameSeed, strategist(desk, catalog), "desk-" + gameSeed, Duration.ofDays(1));
            }

            @Override
            public String name() {
                return "desk";
            }
        };
        GameStory.play(Arena.Config.of(2, seed, true), List.of(planned, opponent)).lines().forEach(System.out::println);
        System.exit(0);
    }

    /** The real strategist, prompt and validation included, with the directory in place of the API. */
    public static StrategistClient strategist(Path desk, Catalog catalog) {
        return new InProcessStrategistClient(new Scheduler(new LlmStrategist("desk", new Desk(desk), ModelPolicy.of(Provider.ANTHROPIC.defaultModel())),
                r -> new PlanRequest(r, new ContextBuilder(catalog).prompt(r))));
    }

    /** Stands in for the API: files instead of a network call. */
    private static final class Desk implements LlmTransport {
        private final Path desk;
        private final AtomicInteger calls = new AtomicInteger();
        private String lastSystem = "";

        private Desk(Path desk) {
            this.desk = desk;
        }

        @Override
        public LlmResult send(LlmRequest request) throws ProviderException {
            String call = String.format("%02d", calls.incrementAndGet());
            try {
                Files.createDirectories(desk);
                if (!request.systemPrefix().equals(lastSystem)) {
                    lastSystem = request.systemPrefix();
                    Files.writeString(desk.resolve(call + ".system.txt"), lastSystem);
                }
                Files.writeString(desk.resolve("schema.json"), request.schemaJson());
                Files.writeString(desk.resolve(call + ".user.txt"), request.userText());
                Path answer = desk.resolve(call + ".answer.json");
                while (!Files.exists(answer)) {
                    Thread.sleep(200);
                }
                return new LlmResult(LlmResult.DONE, Files.readString(answer), Usage.NONE, call);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ProviderException("interrupted", 0, e);
            }
        }
    }
}
