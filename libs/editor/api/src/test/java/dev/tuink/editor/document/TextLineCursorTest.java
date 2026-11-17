package dev.tuink.editor.document;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TextLineCursorTest {
    @Test void defaultReaderHasExactBoundsAndExplicitBorrowedLineLifetime() throws Exception {
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 4; }
            @Override public ImmutableText lineText(int line) { return ImmutableText.of("row" + line); }
        };
        TextLineCursor cursor = source.openLineCursor(1, 2, operation());
        assertThrows(IllegalStateException.class, cursor::line);
        assertThrows(IllegalStateException.class, cursor::lineNumber);
        assertTrue(cursor.next()); assertEquals(1, cursor.lineNumber()); assertEquals("row1", cursor.line().toString());
        assertTrue(cursor.next()); assertEquals(2, cursor.lineNumber()); assertEquals("row2", cursor.line().toString());
        assertFalse(cursor.next()); assertThrows(IllegalStateException.class, cursor::line);
        cursor.close(); cursor.close();
        assertThrows(IllegalStateException.class, cursor::next);
    }

    @Test void persistentPiecesAndNestedSlicesUseTheProvidersCursorWithoutReadLine() throws Exception {
        var opened = new ArrayList<String>();
        ImmutableLineSource a = specialized("a", opened), b = specialized("b", opened);
        ImmutableLineSource pieces = new ImmutableLineSource() {
            @Override public int lineCount() { return 4; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("No random reads"); }
            @Override public List<Span> spans() { return List.of(new Span(a, 1, 2), new Span(b, 0, 2)); }
        };
        try (var cursor = pieces.openLineCursor(1, 2, operation())) {
            assertTrue(cursor.next()); assertEquals(1, cursor.lineNumber()); assertEquals("a2", cursor.line().toString());
            assertTrue(cursor.next()); assertEquals(2, cursor.lineNumber()); assertEquals("b0", cursor.line().toString());
            assertFalse(cursor.next());
        }
        assertEquals(List.of("a:2:1", "b:0:1"), opened);
        opened.clear();
        ImmutableLineSource sliced = ImmutableLineSources.slice(ImmutableLineSources.slice(a, 1, 4), 1, 3);
        try (var cursor = sliced.openLineCursor(0, 2, operation())) {
            assertTrue(cursor.next()); assertEquals(0, cursor.lineNumber()); assertEquals("a2", cursor.line().toString());
            assertTrue(cursor.next()); assertEquals(1, cursor.lineNumber()); assertEquals("a3", cursor.line().toString());
            assertFalse(cursor.next());
        }
        assertEquals(List.of("a:2:2"), opened);
    }

    @Test void residentStringsAreLentWithoutCreatingImmutableTextWrappers() throws Exception {
        String first = new String(new char[] {'a', 'b'}), second = new String(new char[] {'c', 'd'});
        ImmutableLineSource source = ImmutableLineSources.fromStringBacked(List.of(first, second));
        try (var cursor = source.openLineCursor(0, 2, operation())) {
            assertTrue(cursor.next()); assertSame(first, cursor.line());
            assertTrue(cursor.next()); assertSame(second, cursor.line());
            assertFalse(cursor.next());
        }
    }

    @Test void cancellationAndEmptyRangesDoNotReadAnyLine() throws Exception {
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("No reads"); }
        };
        try (var cursor = source.openLineCursor(2, 0, operation())) { assertFalse(cursor.next()); }
        assertThrows(IndexOutOfBoundsException.class, () -> source.openLineCursor(-1, 1, operation()));
        assertThrows(IndexOutOfBoundsException.class, () -> source.openLineCursor(0, 3, operation()));
        TextReadOperation cancelled = new TextReadOperation() {
            @Override public void checkCancelled() throws InterruptedIOException { throw new InterruptedIOException("cancelled"); }
            @Override public boolean cancelled() { return true; }
        };
        try (var cursor = source.openLineCursor(0, 2, cancelled)) {
            assertThrows(InterruptedIOException.class, cursor::next);
        }
    }

    @Test void aShortSpecializedCursorFailsInsteadOfReopeningItsSpan() throws Exception {
        var opened = new ArrayList<String>();
        ImmutableLineSource child = inconsistent("short", -1, opened);
        ImmutableLineSource owner = pieces(2, List.of(new ImmutableLineSource.Span(child, 1, 2)));
        try (var cursor = owner.openLineCursor(0, 2, operation())) {
            assertTrue(cursor.next()); assertEquals("short1", cursor.line().toString());
            assertThrows(IOException.class, cursor::next);
            assertThrows(IllegalStateException.class, cursor::line);
        }
        assertEquals(List.of("short:1:2"), opened, "an early EOF must not restart a child cursor");
    }

    @Test void anOverlongCursorCannotEscapeItsSpanOrHideBehindTheOwnersEnd() throws Exception {
        var opened = new ArrayList<String>();
        ImmutableLineSource child = inconsistent("long", 1, opened);
        ImmutableLineSource next = specialized("next", opened);
        ImmutableLineSource owner = pieces(2, List.of(new ImmutableLineSource.Span(child, 1, 1),
            new ImmutableLineSource.Span(next, 0, 1)));
        try (var cursor = owner.openLineCursor(0, 2, operation())) {
            assertTrue(cursor.next()); assertEquals("long1", cursor.line().toString());
            assertThrows(IOException.class, cursor::next);
        }
        assertEquals(List.of("long:1:1"), opened, "an overlong first cursor cannot consume the next piece");
        opened.clear();
        owner = pieces(2, List.of(new ImmutableLineSource.Span(child, 0, 2)));
        try (var cursor = owner.openLineCursor(0, 2, operation())) {
            assertTrue(cursor.next()); assertTrue(cursor.next());
            assertThrows(IOException.class, cursor::next, "the final piece must also confirm its declared end");
        }
    }

    private static ImmutableLineSource pieces(int count, List<ImmutableLineSource.Span> spans) {
        return new ImmutableLineSource() {
            @Override public int lineCount() { return count; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("No random reads"); }
            @Override public List<Span> spans() { return spans; }
        };
    }

    private static ImmutableLineSource inconsistent(String prefix, int surplus, List<String> opened) {
        return new ImmutableLineSource() {
            @Override public int lineCount() { return 4; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Specialized cursor was bypassed"); }
            @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) {
                opened.add(prefix + ":" + first + ":" + count);
                return new TextLineCursor() {
                    int emitted;
                    @Override public boolean next() { return ++emitted <= count + surplus; }
                    @Override public int lineNumber() { return first + emitted - 1; }
                    @Override public CharSequence line() { return prefix + lineNumber(); }
                    @Override public void close() {}
                };
            }
        };
    }

    private static ImmutableLineSource specialized(String prefix, List<String> opened) {
        ImmutableLineSource memory = ImmutableLineSources.fromStringBacked(List.of(prefix + "0", prefix + "1", prefix + "2", prefix + "3"));
        return new ImmutableLineSource() {
            @Override public int lineCount() { return 4; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Specialized cursor was bypassed"); }
            @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) throws IOException {
                opened.add(prefix + ":" + first + ":" + count);
                return memory.openLineCursor(first, count, operation);
            }
        };
    }

    private static TextReadOperation operation() {
        return new TextReadOperation() {
            @Override public void checkCancelled() {}
            @Override public boolean cancelled() { return false; }
        };
    }
}
