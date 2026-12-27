package ai.brain.reflex;

import static org.junit.jupiter.api.Assertions.assertEquals;

import engine.command.Command;
import org.junit.jupiter.api.Test;

/**
 * docs/architecture.md §6.3: every sealed {@code Command} kind is classified, and the kind-based
 * table agrees with the instance switch's naming convention.
 */
class CommandKindsTest {

    @Test
    void everyCommandKindHasAPreference() {
        Class<?>[] kinds = Command.class.getPermittedSubclasses();
        assertEquals(117, kinds.length, "the engine's Command surface changed: re-check the reflex defaults");
        for (Class<?> kind : kinds) {
            CommandKinds.Preference p = CommandKinds.preferenceOfKind(kind.asSubclass(Command.class));
            String n = kind.getSimpleName();
            if (n.startsWith("Confirm")) {
                assertEquals(CommandKinds.Preference.CONFIRM, p, n);
            } else if (n.startsWith("Pass")) {
                assertEquals(CommandKinds.Preference.PASS, p, n);
            } else if (n.startsWith("Decline")) {
                assertEquals(CommandKinds.Preference.DECLINE, p, n);
            } else if (n.startsWith("Destroy")) {
                assertEquals(CommandKinds.Preference.DESTROY, p, n);
            } else if (n.startsWith("Unpair") || n.startsWith("Unassign") || n.startsWith("Unplace")) {
                assertEquals(CommandKinds.Preference.UNDO, p, n);
            } else {
                assertEquals(CommandKinds.Preference.ACT, p, n);
            }
        }
    }
}
