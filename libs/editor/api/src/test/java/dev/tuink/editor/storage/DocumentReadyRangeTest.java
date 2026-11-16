package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import java.util.List;
import org.junit.jupiter.api.Test;

class DocumentReadyRangeTest {
    @Test void successorContextsKeepDecoderRevisionsUntilTheEncodingActuallyChanges() {
        var source = ImmutableLineSources.fromStringBacked(List.of("prepared"));
        var previous = new DocumentReadyRange(source, 9, 9, "windows-1251", 3, 2, true, 0);
        var context = new DocumentOpenContext(ResourceMode.AUTO, StorageOperation.untracked(), true);
        assertThrows(IllegalArgumentException.class, () -> context.resumeDecoding(previous));
        context.generation(3);
        context.resumeDecoding(previous);
        assertNull(context.readyRange(), "resuming an epoch does not publish a predecessor as new progress");
        assertEquals(2, context.beginDecoding("windows-1251"));
        assertEquals(3, context.beginDecoding("UTF-8"));
        assertThrows(IllegalStateException.class, () -> context.resumeDecoding(previous));
    }

    @Test void decoderFallbackInvalidatesTheMailboxAndCancellationHidesPublishedRanges() throws Exception {
        var context = new DocumentOpenContext(ResourceMode.AUTO, StorageOperation.untracked(), true);
        long revision = context.beginDecoding("UTF-8");
        var source = ImmutableLineSources.fromStringBacked(List.of("prepared"));
        var first = new DocumentReadyRange(source, 9, 1000, "UTF-8", 1, revision, false);
        assertEquals(-1, first.lastLineStartByteOffset(), "providers without byte metadata retain an explicit unknown boundary");
        assertThrows(IllegalArgumentException.class,
            () -> new DocumentReadyRange(source, 9, 1000, "UTF-8", 1, revision, false, 10));
        context.publishReadyRange(first);
        assertSame(first, context.readyRange());
        assertEquals(revision, context.beginDecoding("UTF-8"));
        assertEquals(revision + 1, context.beginDecoding("windows-1251"));
        assertNull(context.readyRange());
        context.publishReadyRange(new DocumentReadyRange(source, 9, 1000, "windows-1251", 1, revision + 1, false));
        assertEquals("prepared", source.lineText(0).toString());
        context.operation().requestCancellation();
        assertNull(context.readyRange());
        assertThrows(java.io.InterruptedIOException.class, () -> context.publishReadyRange(first));
    }
}
