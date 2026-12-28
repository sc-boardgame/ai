package ai.sim;

import ai.api.Json;
import ai.api.Notebook;
import ai.api.Usage;
import ai.brain.seat.Bot;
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
import ai.strategist.context.TalkPrompt;
import ai.strategist.plan.Scheduler;
import ai.strategist.seat.PlanSeat;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A whole game whose planner answers by hand, for testing the AI without an API key:
 * {@code desk <directory> [seed] [opponent] [notebook.json]}. Every request the strategist would send to the model is
 * written to the directory as {@code 01.system.txt} (only when it changes) and {@code 01.user.txt};
 * the game waits for the plan in {@code 01.answer.json}. Player 1 is the planned seat, and looks back at the game when it is over.
 */
public final class DeskGame {

    private DeskGame() {
    }

    public static void main(String[] args) {
        Path desk = Path.of(args[0]);
        long seed = args.length > 1 ? Long.parseLong(args[1]) : 1;
        Arena.BotFactory opponent = ArenaMain.factory(args.length > 2 ? args[2] : "ai");
        Notebook notebook = args.length > 3 ? Json.read(read(Path.of(args[3])), Notebook.class) : Notebook.EMPTY;
        List<PlanSeat> planned = new ArrayList<>();
        Arena.BotFactory factory = new Arena.BotFactory() {
            @Override
            public Bot create(PlayerId seat, Catalog catalog, long gameSeed) {
                PlanSeat bot = new PlanSeat(seat, catalog, gameSeed, strategist(desk, catalog, notebook), "desk-" + gameSeed, Duration.ofDays(1));
                planned.add(bot);
                return bot;
            }

            @Override
            public String name() {
                return "desk";
            }
        };
        GameStory.play(Arena.Config.of(2, seed, true), List.of(factory, opponent)).lines().forEach(System.out::println);
        System.out.println("REVIEW " + Json.write(planned.get(0).lookBack(notebook, Duration.ofDays(1))));
        System.exit(0);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The real strategist, prompt and validation included, with the directory in place of the API. */
    public static StrategistClient strategist(Path desk, Catalog catalog, Notebook notebook) {
        LlmStrategist strategist = new LlmStrategist("desk", new Desk(desk), ModelPolicy.of(Provider.ANTHROPIC.defaultModel(), Provider.ANTHROPIC.chatModel()));
        ContextBuilder context = new ContextBuilder(catalog, notebook);
        return new InProcessStrategistClient(new Scheduler(strategist, r -> new PlanRequest(r, context.prompt(r))),
                r -> strategist.review(r, context.prompt(r)).answer(), t -> strategist.talk(t, TalkPrompt.of(t, catalog)).answer());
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
