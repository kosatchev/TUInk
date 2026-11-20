package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Rect;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MarkdownCaretIntentTest {
    enum Intent { EXACT, USER_NAVIGATED, NEWER_REVISION }

    @ParameterizedTest
    @EnumSource(Intent.class)
    void deferredSourceCaretRequiresItsExactRevisionAndAnUnchangedNavigationIntent(Intent intent) throws Exception {
        var text = new DocumentSnapshot(new DocumentId("caret-intent"), 0, List.of("first row", "", "second target"));
        var input = new FrozenDocumentSource(text, DocumentFileMetadata.newDocument(text.lineCount()), ResourceBinding.unbound());
        var started = new CountDownLatch(1); var release = new CountDownLatch(1);
        var parser = new CommonmarkMarkdownParser();
        try (var service = new MarkdownPreviewService((snapshot, limits, control) -> {
            started.countDown();
            try { if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("Preview gate timed out"); }
            catch (InterruptedException interrupted) { throw new java.util.concurrent.CancellationException(); }
            return parser.parse(snapshot, limits, control);
        }, () -> {}); var state = new MarkdownPreviewState()) {
            state.activate(input, 1, new Rect(0, 1, 30, 7), service);
            assertTrue(started.await(3, TimeUnit.SECONDS));
            state.sourceCaret(text.documentId(), intent == Intent.NEWER_REVISION ? 1 : 0, new TextPosition(2, 5));
            if (intent == Intent.USER_NAVIGATED) state.moveSelection(PreviewSelection.Move.RIGHT, false);
            release.countDown(); state.pending.get(3, TimeUnit.SECONDS);
            assertTrue(state.collect(text.documentId(), text.revision())); assertTrue(state.ready());
            assertEquals(intent == Intent.EXACT ? new TextPosition(2, 5) : new TextPosition(0, 0),
                MarkdownPreviewActions.sourcePosition(state.result.document(), state.cursorOffset()));
        } finally { release.countDown(); }
    }
}
