package ai.app;

import ai.api.Json;
import ai.api.NoteChange;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Supplier;

/**
 * What the seat wrote down in its game, the way managers before 0.19.0 ask for it: only once the
 * game is over. Newer ones read {@code /notes}. {@code GET /review} then says {@code READY}; {@code POST /review} asks for the notes (202,
 * or 409 while the game is on), and from then on both answer {@code DONE} with the changes.
 */
final class Review implements HttpHandler {

    enum State { PLAYING, READY, DONE }

    record Status(State state, String why, List<NoteChange> changes) {
    }

    private final Supplier<List<NoteChange>> notes;
    private Status status = new Status(State.PLAYING, "", List.of());

    Review(Supplier<List<NoteChange>> notes) {
        this.notes = notes;
    }

    synchronized void gameOver() {
        status = new Status(State.READY, "", List.of());
    }

    synchronized boolean isGameOver() {
        return status.state() != State.PLAYING;
    }

    private synchronized Status status(boolean asked) {
        if (asked && status.state() == State.READY) {
            status = new Status(State.DONE, "", notes.get());
            System.out.println("ai-brain: " + status.changes().size() + " changes to the notebook handed over");
        }
        return status;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        boolean asked = exchange.getRequestMethod().equals("POST");
        Status now = status(asked);
        byte[] out = Json.write(now).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(!asked ? 200 : now.state() == State.PLAYING ? 409 : 202, out.length);
        try (var stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }
}
