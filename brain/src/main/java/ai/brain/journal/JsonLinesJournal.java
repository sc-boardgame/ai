package ai.brain.journal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;

/**
 * Writes one JSON object per line: {@code {"seat","seq","round","cluster","provider","command",
 * "candidates":[{"command","score"}],"wallNanos"}}. The structured-log form of the journal
 * (docs/architecture.md §7.4).
 */
public final class JsonLinesJournal implements Journal {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Writer out;

    public JsonLinesJournal(Writer out) {
        this.out = out;
    }

    @Override
    public synchronized void record(DecisionRecord record) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("seat", record.seat().leader());
        node.put("seq", record.seq());
        node.put("round", record.round());
        node.put("cluster", record.cluster().name());
        node.put("provider", record.provider());
        node.put("command", record.command());
        ArrayNode candidates = node.putArray("candidates");
        for (DecisionRecord.ScoredCandidate c : record.candidates()) {
            ObjectNode cn = candidates.addObject();
            cn.put("command", c.command());
            cn.put("score", c.score());
        }
        record.playInstance().ifPresent(i -> node.put("playInstance", i));
        node.put("wallNanos", record.wallNanos());
        try {
            out.write(MAPPER.writeValueAsString(node));
            out.write('\n');
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
