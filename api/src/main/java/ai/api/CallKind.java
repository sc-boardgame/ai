package ai.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Which strategist call a situation asks for (docs/architecture.md §5.10, §7.5): the {@code deep}
 * plan as a round begins, its {@code revise} before each later order is placed or revealed, the
 * {@code repair} of either when it did not work in the rehearsal, or a {@code choice} between
 * numbered options. Wire form is lower case.
 */
public enum CallKind {
    DEEP, REVISE, REPAIR, CHOICE;

    @JsonValue
    public String wire() {
        return name().toLowerCase();
    }

    @JsonCreator
    public static CallKind fromWire(String value) {
        return valueOf(value.toUpperCase());
    }
}
