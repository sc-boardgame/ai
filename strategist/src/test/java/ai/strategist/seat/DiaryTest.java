package ai.strategist.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiaryTest {

    @Test
    void survivesARestartAndEndsOnce(@TempDir Path dir) {
        Path file = dir.resolve("diary.txt");
        Diary.at(file).write("round 1\n");
        Diary again = Diary.at(file);
        again.write("round 2");
        again.end("You won.");
        Diary last = Diary.at(file);
        last.end("You won.");
        assertEquals("round 1\nround 2\n\n=== The game is over\nYou won.\n", last.text());
    }

    @Test
    void aFileItCannotWriteCostsNothing(@TempDir Path dir) {
        Diary diary = Diary.at(dir.resolve("missing").resolve("diary.txt"));
        diary.write("round 1");
        assertEquals("round 1\n", diary.text());
    }

    @Test
    void aLongGameLosesItsMiddle() {
        Diary diary = Diary.inMemory();
        diary.write("first");
        for (int i = 0; i < 30; i++) {
            diary.write("x".repeat(10_000));
        }
        diary.end("You lost.");
        String text = diary.text();
        assertTrue(text.length() < 121_000);
        assertTrue(text.startsWith("first\n") && text.contains("[...]") && text.endsWith("You lost.\n"));
    }
}
