package ai.brain.journal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Keeps every record in order; the arena's and the tests' journal. */
public final class InMemoryJournal implements Journal {

    private final List<DecisionRecord> records = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void record(DecisionRecord record) {
        records.add(record);
    }

    public List<DecisionRecord> records() {
        return List.copyOf(records);
    }
}
