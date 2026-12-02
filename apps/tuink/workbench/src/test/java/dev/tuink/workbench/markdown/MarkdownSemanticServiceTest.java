package dev.tuink.workbench.markdown;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.markdown.MarkdownDocument;
import dev.tuink.markdown.MarkdownParser;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class MarkdownSemanticServiceTest {
    private static DocumentSnapshot text(long revision) {
        return new DocumentSnapshot(new DocumentId("note"), revision, List.of("---", "title: A 😀", "---", "# Body"));
    }
    private static MarkdownDocument model(DocumentSnapshot snapshot) {
        return new MarkdownDocument(snapshot.documentId(), snapshot.revision(), List.of(), List.of());
    }
    @Test void bodyProjectionKeepsSourceCoordinatesAndHasItsOwnCacheEntry() {
        var captured = new AtomicReference<DocumentSnapshot>();
        var calls = new AtomicInteger();
        MarkdownParser parser = (snapshot, limits, control) -> { captured.set(snapshot); calls.incrementAndGet(); return model(snapshot); };
        var source = text(1);
        try (var service = new MarkdownSemanticService(parser, ignored -> () -> {}, () -> false)) {
            service.model(source, true);
            var body = captured.get();
            assertEquals(source.documentId(), body.documentId()); assertEquals(source.revision(), body.revision());
            assertEquals(source.lineCount(), body.lineCount());
            for (int line = 0; line < 3; line++) assertEquals(" ".repeat(source.line(line).length()), body.line(line));
            assertEquals("# Body", body.line(3)); assertEquals("title: A 😀", source.line(1));
            service.model(source, true); assertEquals(1, calls.get());
            service.model(source, false); assertSame(source, captured.get()); assertEquals(2, calls.get());
        }
    }
    @Test void evictionAndShutdownReleaseEveryRetainedModelExactlyOnce() {
        var retained = new AtomicInteger(); var released = new AtomicInteger();
        var service = new MarkdownSemanticService((snapshot, limits, control) -> model(snapshot), ignored -> {
            retained.incrementAndGet(); return released::incrementAndGet;
        }, () -> false);
        service.model(text(1), false); service.model(text(2), false); service.model(text(3), false);
        assertEquals(2, service.cachedModelCount()); assertEquals(1, released.get());
        service.close(); service.close();
        assertEquals(retained.get(), released.get());
        assertThrows(CancellationException.class, () -> service.model(text(4), false));
    }
    @Test void cancellationDuringParsingPreventsLateModelRetention() {
        var cancelled = new AtomicBoolean(); var retained = new AtomicInteger();
        try (var service = new MarkdownSemanticService((snapshot, limits, control) -> {
            cancelled.set(true); return model(snapshot);
        }, ignored -> { retained.incrementAndGet(); return () -> {}; }, cancelled::get)) {
            assertThrows(CancellationException.class, () -> service.model(text(1), false));
            assertEquals(0, retained.get()); assertEquals(0, service.cachedModelCount());
        }
    }
}
