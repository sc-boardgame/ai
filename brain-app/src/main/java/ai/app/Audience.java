package ai.app;

import engine.view.RedactedEvent;

/** Hears what happens at the table, for the in-game chat; must not take long. */
interface Audience {
    Audience NONE = new Audience() {
    };

    /** The stream is open: from here on every chat message is heard. */
    default void onConnected() {
    }

    default void onChat(TableChat.ChatMessage message) {
    }

    /** A game event, in order. */
    default void onEvent(RedactedEvent event) {
    }
}
