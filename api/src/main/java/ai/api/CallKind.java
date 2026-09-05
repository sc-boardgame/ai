package ai.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Which strategist call a situation asks for (docs/architecture.md §5.10, §7.5): the fast
 * {@code draft} and the {@code deep} round plan, a battle {@code stance}, and the end-of-round
 * {@code reflection} memo. Wire form is lower case.
 */
public enum CallKind {
    DRAFT, DEEP, STANCE, REFLECTION;

    @JsonValue
    public String wire() {
        return name().toLowerCase();
    }

    @JsonCreator
    public static CallKind fromWire(String value) {
        return valueOf(value.toUpperCase());
    }
}
