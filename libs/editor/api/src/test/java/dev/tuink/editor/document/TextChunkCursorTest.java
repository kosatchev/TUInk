package dev.tuink.editor.document;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InterruptedIOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class TextChunkCursorTest {
    @Test void residentChunksPreserveSurrogatesOffsetsAndTheRealEndWithoutImportingText() throws Exception {
        String value = "a🙂界".repeat(10000);
        var source = ImmutableLineSources.fromStringBacked(List.of(value, ""));
        var before = ImmutableText.work();
        StringBuilder restored = new StringBuilder();
        try (var chunks = source.openLineChunks(0, 3, operation())) {
            CharSequence borrowed = null;
            while (chunks.next()) {
                assertEquals(restored.length(), chunks.startUtf16());
                assertTrue(chunks.text().length() <= 4);
                assertFalse(Character.isLowSurrogate(chunks.text().charAt(0)));
                assertFalse(Character.isHighSurrogate(chunks.text().charAt(chunks.text().length() - 1)));
                if (borrowed == null) borrowed = chunks.text(); else assertSame(borrowed, chunks.text());
                restored.append(chunks.text());
                assertEquals(restored.length() == value.length(), chunks.complete());
            }
            assertThrows(IllegalStateException.class, chunks::text);
        }
        assertEquals(value, restored.toString());
        assertEquals(before, ImmutableText.work());
        try (var chunks = source.openLineChunks(1, 3, operation())) {
            assertTrue(chunks.next()); assertEquals(0, chunks.startUtf16());
            assertEquals(0, chunks.text().length()); assertTrue(chunks.complete());
            assertFalse(chunks.next());
        }
    }

    @Test void slicesPreserveSpecializedChunkReadersAndCancellation() throws Exception {
        int[] opens = {0};
        var source = new ImmutableLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Whole line read"); }
            @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation) {
                assertEquals(1, line); opens[0]++;
                return TextChunkCursors.resident("specialized🙂", maximum, operation);
            }
        };
        var sliced = ImmutableLineSources.slice(source, 1, 2);
        boolean[] cancelled = {false};
        TextReadOperation operation = new TextReadOperation() {
            @Override public void checkCancelled() throws InterruptedIOException {
                if (cancelled[0]) throw new InterruptedIOException("cancelled");
            }
            @Override public boolean cancelled() { return cancelled[0]; }
        };
        try (var chunks = sliced.openLineChunks(0, 4, operation)) {
            assertTrue(chunks.next()); assertEquals("spec", chunks.text().toString());
            cancelled[0] = true;
            assertThrows(InterruptedIOException.class, chunks::next);
        }
        assertEquals(1, opens[0]);
        var resident = ImmutableLineSources.fromStringBacked(List.of("x"));
        assertThrows(IllegalArgumentException.class, () -> resident.openLineChunks(0, 0, operation()));
        assertThrows(IndexOutOfBoundsException.class, () -> resident.openLineChunks(1, 8, operation()));
    }

    private static TextReadOperation operation() {
        return new TextReadOperation() {
            @Override public void checkCancelled() {}
            @Override public boolean cancelled() { return false; }
        };
    }
}
