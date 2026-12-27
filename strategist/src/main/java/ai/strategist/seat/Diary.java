package ai.strategist.seat;

import ai.api.RoundPlan;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.stream.Collectors;

/**
 * What a seat saw and decided in one game, written down as it plays and read once, in the review
 * after the game. With a file it survives a restart of the container.
 */
public final class Diary {

    /** About 30,000 tokens; a long game with six players can write more, and then its middle is left out. */
    private static final int LIMIT = 120_000;
    private static final String END = "=== The game is over";

    private final Path file;
    private final StringBuilder text = new StringBuilder();

    private Diary(Path file) {
        this.file = file;
    }

    public static Diary inMemory() {
        return new Diary(null);
    }

    /** Goes on with what is in the file. A file that cannot be read or written costs the memory of a restart, never the game. */
    public static Diary at(Path file) {
        Diary diary = new Diary(file);
        try {
            if (Files.exists(file)) {
                diary.text.append(Files.readString(file));
            }
        } catch (IOException e) {
            System.err.println("the diary of this game cannot be read: " + e);
        }
        return diary;
    }

    /** One order of a plan on a line. */
    public static String line(RoundPlan.Order o) {
        return o.type() + "@" + o.planet() + " " + o.purpose() + " "
                + o.moves().stream().map(m -> m.count() + " " + m.unit() + " " + m.from() + "/" + m.fromArea() + ">" + m.toArea()).toList()
                + o.buys().stream().map(b -> b.count() + " " + b.item() + (b.area() >= 0 ? "/" + b.area() : "")
                + (b.toPlanet().isEmpty() ? "" : ">" + b.toPlanet())).toList();
    }

    /**
     * The same without anything the model put into words: once advice from the chat went into its
     * plans, its words may be an opponent's, and the review writes them into a notebook that every AI reads.
     */
    static String wordless(RoundPlan plan) {
        return plan(new RoundPlan("", plan.orders().stream().map(o -> new RoundPlan.Order(o.type(), o.planet(), "", o.moves(), o.buys())).toList(), ""));
    }

    static String plan(RoundPlan plan) {
        return plan.goal() + plan.orders().stream().map(o -> "\n  " + line(o)).collect(Collectors.joining());
    }

    synchronized void write(String entry) {
        String line = entry.stripTrailing() + "\n";
        text.append(line);
        if (file != null) {
            try {
                Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                System.err.println("the diary of this game cannot be written: " + e);
            }
        }
    }

    synchronized void end(String how) {
        if (!ended()) {
            write("\n" + END + "\n" + how);
        }
    }

    public synchronized boolean ended() {
        return text.indexOf(END) >= 0;
    }

    public synchronized String text() {
        return text.length() <= LIMIT ? text.toString()
                : text.substring(0, LIMIT / 2) + "\n[...]\n" + text.substring(text.length() - LIMIT / 2);
    }
}
