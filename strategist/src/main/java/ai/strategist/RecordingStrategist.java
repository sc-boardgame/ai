package ai.strategist;

import ai.api.GameReview;
import ai.api.TableTalk;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Wraps any strategist and writes every response as a {@link Recording} — the recorder whose
 * output a {@link RecordedStrategist} replays (docs/architecture.md §5.9 "LLM responses are
 * replayed from the journal"). Records are kept in memory and, if a writer is given, appended to
 * it as JSON lines.
 */
public final class RecordingStrategist implements Strategist {

    private final Strategist inner;
    private final Writer out;
    private final List<Recording> recordings = new ArrayList<>();

    public RecordingStrategist(Strategist inner, Writer out) {
        this.inner = inner;
        this.out = out;
    }

    public RecordingStrategist(Strategist inner) {
        this(inner, null);
    }

    @Override
    public CompletableFuture<PlanResponse> plan(PlanRequest request) {
        return inner.plan(request).thenApply(response -> {
            record(Recording.of(request, response));
            return response;
        });
    }

    @Override
    public ReviewResponse review(GameReview review, Prompt prompt) {
        return inner.review(review, prompt);
    }

    @Override
    public TalkResponse talk(TableTalk talk, Prompt prompt) {
        return inner.talk(talk, prompt);
    }

    private synchronized void record(Recording r) {
        recordings.add(r);
        if (out != null) {
            try {
                out.write(r.toJsonLine());
                out.write('\n');
                out.flush();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    public synchronized List<Recording> recordings() {
        return List.copyOf(recordings);
    }

    @Override
    public String name() {
        return inner.name();
    }
}
