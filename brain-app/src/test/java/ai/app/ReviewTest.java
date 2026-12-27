package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.GameReview;
import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Notebook;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ReviewTest {

    private static final String EMPTY = "{\"notes\":[]}";
    private final HttpClient http = HttpClient.newHttpClient();
    private HttpServer server;

    private void serve(Review review) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/review", review);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.uri(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/review")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String body) throws Exception {
        return send(HttpRequest.newBuilder().POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private Review.Status get() throws Exception {
        return Json.read(send(HttpRequest.newBuilder().GET()).body(), Review.Status.class);
    }

    private Review.Status settled() throws Exception {
        Review.Status s = get();
        for (int i = 0; i < 200 && s.state() == Review.State.THINKING; i++) {
            Thread.sleep(10);
            s = get();
        }
        return s;
    }

    @Test
    void looksBackOnceAndOnlyWhenTheGameIsOver() throws Exception {
        List<Notebook> asked = new ArrayList<>();
        CountDownLatch thinking = new CountDownLatch(1);
        NoteChange change = new NoteChange(NoteChange.Action.ADD, 0, 0, "battles", Notebook.Scope.ANY, "Attack last.", "round 2");
        Review review = new Review(n -> {
            asked.add(n);
            try {
                thinking.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return GameReview.Answer.of(List.of(change));
        });
        serve(review);
        assertEquals(409, post(EMPTY).statusCode());
        assertEquals(Review.State.PLAYING, get().state());
        review.gameOver();
        assertEquals(Review.State.READY, get().state());
        assertEquals(400, post("nonsense").statusCode());
        assertEquals(202, post(EMPTY).statusCode());
        assertEquals(202, post(EMPTY).statusCode());
        assertEquals(Review.State.THINKING, get().state());
        thinking.countDown();
        assertEquals(new Review.Status(Review.State.DONE, "", List.of(change)), settled());
        assertEquals(List.of(Notebook.EMPTY), asked);
    }

    @Test
    void saysWhyThereIsNoAnswer() throws Exception {
        Review review = new Review(n -> {
            throw new IllegalStateException("broken");
        });
        serve(review);
        review.gameOver();
        post(EMPTY);
        Review.Status s = settled();
        assertEquals(Review.State.FAILED, s.state());
        assertTrue(s.why().contains("broken"), s.why());
    }
}
