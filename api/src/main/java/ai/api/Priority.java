package ai.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * A situation's priority (docs/architecture.md §7.5): {@code background} work runs on the
 * opponents' time; an {@code urgent} report pre-empts background work for the seat and is what the
 * brain long-polls for when the surprise score of §5.11 says a wait is worth it.
 */
public enum Priority {
    BACKGROUND, URGENT;

    @JsonValue
    public String wire() {
        return name().toLowerCase();
    }

    @JsonCreator
    public static Priority fromWire(String value) {
        return valueOf(value.toUpperCase());
    }
}
