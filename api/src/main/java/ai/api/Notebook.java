package ai.api;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The lessons all AI players share across games. The manager keeps it, checks every change and
 * enforces its limits; a seat gets a copy as it is filled and writes down changes as it plays
 * ({@link RoundPlan#lessons}).
 */
public record Notebook(List<Note> notes) {

    public static final Notebook EMPTY = new Notebook(List.of());

    /** How many notes a section holds, and as many again may wait in it. The manager enforces these; the AI is told. */
    public static final int SECTION_LIMIT = 10;
    public static final int TEXT_LIMIT = 250;
    public static final int NEW_PER_GAME = 3;

    private static final List<String> FACTIONS = List.of("ALDARIS", "KERRIGAN", "MENGSK", "OVERMIND", "RAYNOR", "TASSADAR");
    private static final List<String> GENERAL = List.of("opening", "economy", "battles", "cards", "winning");

    public Notebook {
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /** Which game a note holds for. */
    public enum Scope {
        ANY, BASE, BROOD_WAR;

        public boolean covers(boolean broodWar) {
            return this == ANY || (this == BROOD_WAR) == broodWar;
        }
    }

    /**
     * @param games   how many games support it, {@code against} how many contradict it
     * @param pinned  written or kept by a person: no AI changes it
     * @param waiting seen in too few games to count as proven: a tip
     */
    public record Note(long id, String section, Scope ruleset, String text, int games, int against, boolean pinned, boolean waiting) {
    }

    /** The sections that concern a seat, in the order they are shown. */
    public static List<String> sections(String faction, List<String> opponents) {
        return Stream.of(GENERAL.stream(), Stream.of(playing(faction)), opponents.stream().distinct().sorted().map(Notebook::against))
                .flatMap(s -> s).toList();
    }

    public static List<String> allSections() {
        return Stream.of(GENERAL.stream(), FACTIONS.stream().map(Notebook::playing), FACTIONS.stream().map(Notebook::against))
                .flatMap(s -> s).toList();
    }

    public static String title(String section) {
        return switch (section) {
            case "opening" -> "Setup and opening";
            case "economy" -> "Orders and economy";
            case "battles" -> "Battles";
            case "cards" -> "Cards and technology";
            case "winning" -> "Winning";
            default -> Arrays.stream(section.split("-")).map(w -> w.substring(0, 1).toUpperCase(Locale.ROOT) + w.substring(1))
                    .reduce((a, b) -> a + " " + b).orElse(section);
        };
    }

    private static String playing(String faction) {
        return "playing-" + faction.toLowerCase(Locale.ROOT);
    }

    private static String against(String faction) {
        return "against-" + faction.toLowerCase(Locale.ROOT);
    }

    public List<Note> in(String section, boolean broodWar) {
        return notes.stream().filter(n -> n.section().equals(section) && n.ruleset().covers(broodWar)).toList();
    }
}
