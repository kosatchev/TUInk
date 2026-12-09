package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogContractsTest {
    @Test void onlyVerifiedTextFromTheFirstByteAfterTheBomCoversTheFile() {
        var offsets = List.of(3L);
        assertTrue(new LogFrame(1, 1, 3, 7, 7, List.of("tail"), false, true, false,
            LogFrame.Change.INITIAL, offsets, "UTF-8", BomKind.UTF_8).coversAllText());
        assertFalse(new LogFrame(1, 1, 3, 7, 7, List.of("tail"), false, true, false,
            LogFrame.Change.INITIAL, offsets, "UTF-8").coversAllText());
        assertFalse(new LogFrame(1, 1, 3, 7, 7, List.of("tail"), false, true, true,
            LogFrame.Change.INITIAL, offsets, "UTF-8", BomKind.UTF_8).coversAllText());
        assertThrows(IllegalArgumentException.class, () -> new LogFrame(1, 1, 2, 7, 7, List.of("tail"),
            false, true, false, LogFrame.Change.INITIAL, offsets, "UTF-8", BomKind.UTF_8));
    }

    @Test void framesAreDefensiveLogicalTextAndOptionsKeepExplicitBounds() {
        var text = new ArrayList<>(List.of("first", "partial😀"));
        var frame = new LogFrame(1, 1, 0, 20, 20, text, false, true, false, LogFrame.Change.INITIAL);
        text.clear();
        assertEquals("", frame.encodingName(), "legacy providers can leave the actual codec unknown");
        var indexed = new LogFrame(1, 1, 0, 20, 20, frame.lines(), false, true, false,
            LogFrame.Change.INITIAL, List.of(0L, 6L));
        assertEquals("", indexed.encodingName());
        var decoded = new LogFrame(1, 1, 0, 20, 20, frame.lines(), false, true, false,
            LogFrame.Change.INITIAL, List.of(0L, 6L), "UTF-8");
        assertEquals("UTF-8", decoded.encodingName());
        assertEquals(2, frame.lines().size());
        assertThrows(UnsupportedOperationException.class, () -> frame.lines().clear());
        assertThrows(IllegalArgumentException.class,
            () -> new LogFrame(1, 1, 0, 1, 1, List.of("broken\ud800"), false, true, false, LogFrame.Change.INITIAL));
        assertThrows(IllegalArgumentException.class,
            () -> new LogFrame(1, 1, 0, 1, 1, List.of("two\nlines"), false, true, false, LogFrame.Change.INITIAL));
        assertEquals(2000, LogReadOptions.DEFAULT.maximumLines());
        assertEquals(2 * 1024 * 1024, LogReadOptions.DEFAULT.maximumBytes());
        assertEquals(DocumentOpenMode.UTF_16LE, LogReadOptions.DEFAULT.withOpenMode(DocumentOpenMode.UTF_16LE).openMode());
        assertThrows(IllegalArgumentException.class, () -> new LogReadOptions(DocumentOpenMode.DETECT, 0, 128, 128));
        assertThrows(IllegalArgumentException.class, () -> new LogReadOptions(DocumentOpenMode.DETECT, 10, Integer.MAX_VALUE, 128));
    }
}
