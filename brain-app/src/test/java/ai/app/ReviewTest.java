package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Notebook;
import ai.strategist.seat.Notes;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ReviewTest {

    private final HttpClient http = HttpClient.newHttpClient();
    private HttpServer server;
    private static final NoteChange CHANGE = new NoteChange(NoteChange.Action.ADD, -1, 0, "battles", Notebook.Scope.ANY, "Attack last.", "round 2");

    private void serve(Review review) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/review", review);
        server.createContext("/notes", Main.notes(() -> new Notes.Log("log-1", List.of(CHANGE))));
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpResponse<String> send(HttpRequest.Builder request, String path) throws Exception {
        return http.send(request.uri(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post() throws Exception {
        return send(HttpRequest.newBuilder().POST(HttpRequest.BodyPublishers.ofString("{\"notes\":[]}")), "/review");
    }

    private Review.Status get() throws Exception {
        return Json.read(send(HttpRequest.newBuilder().GET(), "/review").body(), Review.Status.class);
    }

    @Test
    void handsTheNotesOverOnlyWhenTheGameIsOver() throws Exception {
        Review review = new Review(() -> List.of(CHANGE));
        serve(review);
        assertEquals(409, post().statusCode());
        assertEquals(new Review.Status(Review.State.PLAYING, "", List.of()), get());
        review.gameOver();
        assertEquals(new Review.Status(Review.State.READY, "", List.of()), get());
        assertEquals(202, post().statusCode());
        assertEquals(new Review.Status(Review.State.DONE, "", List.of(CHANGE)), get());
        assertEquals(202, post().statusCode());
    }

    @Test
    void showsTheNotesDuringTheGame() throws Exception {
        serve(new Review(List::of));
        assertEquals("{\"id\":\"log-1\",\"changes\":[" + Json.write(CHANGE) + "]}", send(HttpRequest.newBuilder().GET(), "/notes").body());
    }
}
