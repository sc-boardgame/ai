package ai.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Which strategist call a situation asks for (docs/architecture.md §5.10, §7.5): the {@code deep}
 * round plan, or the {@code repair} of one that did not work in the rehearsal. Wire form is lower case.
 */
public enum CallKind {
    DEEP, REPAIR;

    @JsonValue
    public String wire() {
        return name().toLowerCase();
    }

    @JsonCreator
    public static CallKind fromWire(String value) {
        return valueOf(value.toUpperCase());
    }
}
