package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import java.util.List;
import org.junit.jupiter.api.Test;

class DocumentCheckpointsTest {
    @Test void pendingSaveTracksItsDescendantsEvenAfterTheSourceStateLeavesTheCache() {
        var history = new DocumentCheckpoints();
        Object namespace = new Object();
        history.enabled(true);
        history.observeState(namespace, 1);
        capture(history, ImmutableLineSources.fromStrings(List.of("opened")));
        history.transition(namespace, 1, 2, false);
        var save = history.beginSave(namespace, 2);
        for (long id = 2; id < 4096; id++) history.transition(namespace, id, id + 1, false);

        history.observeState(namespace, 2);
        history.capture(ImmutableLineSources.fromStrings(List.of("saved")), DocumentFileMetadata.newDocument(1),
            ResourceBinding.unbound(), DocumentCheckpoints.Kind.SAVED, save);
        history.observeState(namespace, 4096);
        capture(history, ImmutableLineSources.fromStrings(List.of("later")));
        assertEquals(1, history.entries().get(1).derivedFromId());
        assertEquals(2, history.entries().get(2).derivedFromId());
    }

    @Test void clearingHistoryDuringAWriteDisconnectsThePendingSource() {
        var history = new DocumentCheckpoints();
        Object namespace = new Object();
        history.enabled(true);
        history.observeState(namespace, 1);
        var text = ImmutableLineSources.fromStrings(List.of("base"));
        capture(history, text);
        var save = history.beginSave(namespace, 1);
        history.transition(namespace, 1, 2, false);
        history.restart();
        history.observeState(namespace, 1);
        history.capture(text, DocumentFileMetadata.newDocument(1), ResourceBinding.unbound(),
            DocumentCheckpoints.Kind.SAVED, save);
        assertEquals(0, history.entries().getFirst().derivedFromId());
        history.observeState(namespace, 2);
        capture(history, ImmutableLineSources.fromStrings(List.of("later")));
        assertEquals(0, history.entries().getLast().derivedFromId());
    }

    @Test void sequentialEventsWithoutEditorStateDoNotInventCausalParents() {
        var history = new DocumentCheckpoints(); history.enabled(true);
        capture(history, ImmutableLineSources.fromStrings(List.of("first")));
        capture(history, ImmutableLineSources.fromStrings(List.of("unrelated")));
        assertEquals(1, history.entries().get(1).previousId());
        assertEquals(0, history.entries().get(1).derivedFromId());
    }
    @Test void chronologyAndProvenanceRemainIndependentAfterUndoAndANewBranch() {
        var history = new DocumentCheckpoints(); Object namespace = new Object();
        history.observeState(namespace, 1); history.enabled(true);
        var root = ImmutableLineSources.fromStrings(List.of("base")); capture(history, root);
        history.transition(namespace, 1, 2, false); // Intermediate unsaved state.
        history.transition(namespace, 2, 3, false); capture(history, ImmutableLineSources.fromStrings(List.of("later")));
        history.transition(namespace, 3, 2, true); // Undo to an unsaved state derived from L1.
        history.transition(namespace, 2, 4, false); capture(history, ImmutableLineSources.fromStrings(List.of("branch")));
        var branch = history.entries().get(2);
        assertEquals(2, branch.previousId()); assertEquals(1, branch.derivedFromId());
        assertEquals(2, history.previous(branch).id());
        history.transition(namespace, 4, 999, true);
        capture(history, root); assertEquals(0, history.entries().get(3).derivedFromId(), "An unknown restored state must not invent ancestry");
    }
    @Test void prunedOrFailedPredecessorsRemainUnavailableInsteadOfBecomingEmptyFiles() {
        var history = new DocumentCheckpoints(); history.enabled(true);
        var root = ImmutableLineSources.fromStrings(List.of("text"));
        for (int i = 0; i < 140; i++) capture(history, root);
        var oldest = history.entries().get(0);
        assertTrue(oldest.previousId() > 0); assertNull(history.previous(oldest));
        history.allocationFailure(); capture(history, root);
        var newest = history.entries().get(history.entries().size() - 1);
        assertTrue(newest.previousId() > 0); assertNull(history.previous(newest), "A failed capture leaves a real gap");
    }
    @Test void equalConfirmedBytesShareContentButKeepDistinctEventsAndFormatMetadata() {
        ContentFingerprint fingerprint = new ContentFingerprint("a".repeat(64), 4);
        ResourceId id = () -> "checkpoint-fixture";
        DocumentResource resource = new DocumentResource() {
            public ResourceId id() { return id; }
            public String displayName() { return "fixture"; }
            public String nameHint() { return "fixture"; }
            public DocumentStorage storage() { throw new AssertionError("Capturing history performs no I/O"); }
        };
        ResourceVersion version = new ResourceVersion() {
            public ResourceId resourceId() { return id; }
            public ContentFingerprint contentFingerprint() { return fingerprint; }
        };
        var binding = new ResourceBinding(resource, SaveDisposition.REPLACE_EXISTING, version);
        var history = new DocumentCheckpoints(); history.enabled(true);
        var first = ImmutableLineSources.fromStrings(List.of("same"));
        var second = ImmutableLineSources.fromStrings(List.of("same")); assertNotSame(first, second);
        var lf = DocumentFileMetadata.newDocument(1);
        var crlf = DocumentFileMetadata.canonical(java.nio.charset.StandardCharsets.UTF_8, BomKind.NONE, "\r\n", 1);
        history.capture(first, lf, binding, DocumentCheckpoints.Kind.SAVED);
        history.capture(second, crlf, binding, DocumentCheckpoints.Kind.SAVED);
        var a = history.entries().get(0); var b = history.entries().get(1);
        assertNotEquals(a.id(), b.id()); assertSame(a.text(), b.text()); assertEquals(a.fingerprint(), b.fingerprint());
        assertSame(crlf, b.metadata()); assertEquals("\n", a.metadata().defaultLineSeparator());
        history.capture(second, lf, binding, DocumentCheckpoints.Kind.OPENED);
        assertNull(history.entries().get(2).fingerprint(), "A current buffer captured on enable must not borrow an old disk digest");
    }
    @Test void disabledHistoryDoesNotInspectContentAndRepeatedSavesShareTheirRoot() {
        var history = new DocumentCheckpoints();
        ImmutableLineSource forbidden = source(1, 64, true);
        history.capture(forbidden, DocumentFileMetadata.newDocument(1), ResourceBinding.unbound(), DocumentCheckpoints.Kind.OPENED);
        assertTrue(history.entries().isEmpty());
        var root = ImmutableLineSources.fromStrings(List.of("same text")); history.enabled(true);
        capture(history, root); capture(history, root);
        assertEquals(2, history.entries().size());
        assertSame(root, history.entries().get(0).text()); assertSame(root, history.entries().get(1).text());
        assertNotEquals(history.entries().get(0).id(), history.entries().get(1).id());
        history.enabled(false); assertTrue(history.entries().isEmpty());
    }
    @Test void retentionCountsSharedContentOnceAndBoundsAdditionalOldContentWithoutReadingLines() {
        var history = new DocumentCheckpoints(); history.enabled(true);
        var base = source(1, 40L * 1024 * 1024, false); capture(history, base);
        var inserted = source(1, 128, false);
        ImmutableLineSource shared = new ImmutableLineSource() {
            public int lineCount() { return 2; }
            public ImmutableText lineText(int index) { throw new AssertionError("Capture must not read text"); }
            public List<Span> spans() { return List.of(new Span(base, 0, 1), new Span(inserted, 0, 1)); }
        };
        capture(history, shared); assertEquals(2, history.entries().size());
        capture(history, source(1, 40L * 1024 * 1024, false));
        assertEquals(1, history.entries().size()); assertTrue(history.limited());
    }
    @Test void countsAreBoundedAndTransferredPinsSurviveTheirOriginalOwner() {
        var history = new DocumentCheckpoints(); history.enabled(true);
        var root = ImmutableLineSources.fromStrings(List.of("value"));
        for (int i = 0; i < 150; i++) capture(history, root);
        assertEquals(DocumentCheckpoints.MAX_ENTRIES, history.entries().size()); assertTrue(history.limited());
        var replacement = new DocumentCheckpoints(); replacement.inherit(history);
        assertSame(history.entries(), replacement.entries()); history.enabled(false);
        assertEquals(128, replacement.entries().size());
    }
    @Test void optionalCaptureFailureKeepsExistingVersionsAndReportsTheGap() {
        var history = new DocumentCheckpoints(); history.enabled(true);
        var root = ImmutableLineSources.fromStrings(List.of("saved")); capture(history, root);
        ImmutableLineSource unavailable = new ImmutableLineSource() {
            public int lineCount() { return 1; }
            public ImmutableText lineText(int index) { throw new AssertionError(); }
            public List<Span> spans() { throw new OutOfMemoryError("synthetic optional allocation failure"); }
        };
        assertDoesNotThrow(() -> capture(history, unavailable));
        assertEquals(1, history.entries().size()); assertFalse(history.failure().isEmpty());
    }
    private static void capture(DocumentCheckpoints history, ImmutableLineSource source) {
        history.capture(source, DocumentFileMetadata.newDocument(source.lineCount()), ResourceBinding.unbound(), DocumentCheckpoints.Kind.SAVED);
    }
    private static ImmutableLineSource source(int lines, long bytes, boolean forbidden) {
        return new ImmutableLineSource() {
            public int lineCount() { return lines; }
            public ImmutableText lineText(int line) { throw new AssertionError("No eager line reads"); }
            public long retainedContentBytes() { return bytes; }
            public List<Span> spans() { if (forbidden) throw new AssertionError("Disabled capture inspected content"); return ImmutableLineSource.super.spans(); }
        };
    }
}
