package ai.app;

import ai.api.GameReview;
import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Notebook;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;

/**
 * What the seat learned from its game, for whoever keeps the notebook. {@code POST /review} with
 * the {@link Notebook} as it is now starts the look back, once: 202, or 409 while the game is on.
 * {@code GET /review} says how far it is and, when it is done, which changes to the notebook it asks for.
 */
final class Review implements HttpHandler {

    enum State { PLAYING, READY, THINKING, DONE, FAILED }

    record Status(State state, String why, List<NoteChange> changes) {
    }

    /** Far more than a full notebook takes. */
    private static final int LARGEST = 1_000_000;

    private final Function<Notebook, GameReview.Answer> lookBack;
    private Status status = new Status(State.PLAYING, "", List.of());

    Review(Function<Notebook, GameReview.Answer> lookBack) {
        this.lookBack = lookBack;
    }

    synchronized void gameOver() {
        status = new Status(State.READY, "", List.of());
    }

    synchronized boolean isGameOver() {
        return status.state() != State.PLAYING;
    }

    synchronized Status status() {
        return status;
    }

    /** Whether the review is under way or done after this. */
    synchronized boolean start(Notebook notebook) {
        if (status.state() == State.READY) {
            status = new Status(State.THINKING, "", List.of());
            Thread.ofVirtual().start(() -> finish(notebook));
        }
        return status.state() != State.PLAYING;
    }

    private void finish(Notebook notebook) {
        GameReview.Answer answer;
        try {
            answer = lookBack.apply(notebook);
        } catch (RuntimeException e) {
            answer = GameReview.Answer.none(e.toString());
        }
        synchronized (this) {
            status = new Status(answer.answered() ? State.DONE : State.FAILED, answer.why(), answer.changes());
        }
        System.out.println("ai-brain: looked back at the game: " + (answer.answered() ? answer.changes().size() + " changes to the notebook" : answer.why()));
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        int code = 200;
        if (exchange.getRequestMethod().equals("POST")) {
            try {
                byte[] body = exchange.getRequestBody().readNBytes(LARGEST);
                code = start(Json.read(new String(body, StandardCharsets.UTF_8), Notebook.class)) ? 202 : 409;
            } catch (IllegalArgumentException e) {
                code = 400;
            }
        }
        byte[] out = Json.write(status()).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, out.length);
        try (var stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }
}
