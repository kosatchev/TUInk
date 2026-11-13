package dev.tuink.highlight.regex;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentView;
import dev.tuink.editor.document.TextReadPendingException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ColdPrefixContextTest {
    @Test
    void distantColdContextIsUnknownWithoutPreparingPagesOrRepeatedPrefixProbes() {
        Source source = new Source();
        var cache = cache();
        var unknown = cache.before(source, 999_999_999, 0, 65_536, new HighlightWork(1_048_576));
        assertFalse(unknown.complete());
        assertFalse(unknown.advanced());
        assertTrue(unknown.permanentlyUnavailable());
        for (int frame = 0; frame < 10; frame++) {
            assertFalse(cache.before(source, 999_999_999, 0, 65_536, new HighlightWork(1_048_576)).complete());
        }
        assertEquals(1, source.probes.get());
        assertEquals(0, source.reads.get(), "optional syntax context must not schedule offscreen page I/O");
        source.revision++;
        cache.before(source, 999_999_999, 0, 65_536, new HighlightWork(1_048_576));
        assertEquals(2, source.probes.get(), "unknown context is fenced by revision");
    }

    @Test
    void provenResidentPrefixIsKeptAndVisibleBoundaryCanRecoverUnknownContext() {
        Source source = new Source();
        source.resident = 1;
        var cache = cache();
        var unknown = cache.before(source, 5, 0, 65_536, new HighlightWork(1_048_576));
        assertFalse(unknown.complete());
        assertEquals(1, cache.before(source, 1, 0, 65_536, new HighlightWork(1_048_576)).state());
        source.resident = 6;
        // Moving the viewport onto the old boundary makes its prefix resident;
        // the next visible line can establish exact state again.
        var recovered = cache.before(source, 5, 0, 65_536, new HighlightWork(1_048_576));
        assertTrue(recovered.complete());
        assertEquals(5, recovered.state());
        assertEquals(0, source.reads.get());
    }

    @Test
    void ordinaryResidentDocumentsStillComputeExactPrefixState() {
        Source source = new Source(); source.resident = 10;
        var resolved = cache().before(source, 7, 0, 65_536, new HighlightWork(1_048_576));
        assertTrue(resolved.complete());
        assertEquals(7, resolved.state());
        assertEquals(7, source.probes.get());
    }

    private static BoundedLineContext<Integer> cache() {
        return new BoundedLineContext<>(0, state -> 1, (text, line, before, work) -> before + 1);
    }

    private static final class Source implements DocumentView {
        final AtomicInteger probes = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        int resident;
        long revision;
        @Override public DocumentId documentId() { return new DocumentId("cold-prefix"); }
        @Override public long revision() { return revision; }
        @Override public int lineCount() { return 1_000_000_000; }
        @Override public String line(int index) {
            probes.incrementAndGet();
            if (index >= resident) throw new TextReadPendingException(operation -> reads.incrementAndGet());
            return "line";
        }
    }
}
