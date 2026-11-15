package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogContractsTest {
    @Test void framesAreDefensiveLogicalTextAndOptionsKeepExplicitBounds() {
        var text = new ArrayList<>(List.of("first", "partial😀"));
        var frame = new LogFrame(1, 1, 0, 20, 20, text, false, true, false, LogFrame.Change.INITIAL);
        text.clear();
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
