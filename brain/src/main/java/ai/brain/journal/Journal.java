package ai.brain.journal;

/** A sink for {@link DecisionRecord}s. Implementations decide where records go. */
public interface Journal {

    void record(DecisionRecord record);

    /** A journal that drops everything. */
    Journal NONE = record -> {
    };
}
