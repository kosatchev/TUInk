package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DocumentOpenPreviewTest {
    @Test void previewIsDefensiveAndEnforcesLogicalTextAndBothBounds() {
        var lines = new ArrayList<>(List.of("head"));
        var preview = preview(lines);
        lines.set(0, "changed");
        assertEquals(List.of("head"), preview.headLines());
        assertThrows(UnsupportedOperationException.class, () -> preview.headLines().add("another"));
        assertThrows(IllegalArgumentException.class, () -> preview(List.of("line\nnext")));
        assertThrows(IllegalArgumentException.class, () -> preview(List.of("\ud800")));
        assertThrows(IllegalArgumentException.class, () -> preview(java.util.Collections.nCopies(201, "")));
        assertThrows(IllegalArgumentException.class,
            () -> preview(List.of("x".repeat(DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT + 1))));
    }

    @Test void perOpenMailboxHasNoQueueAndCancellationHidesAResidentPreview() throws Exception {
        var operation = new StorageOperation(StorageOperation.Phase.STAGING);
        var context = new DocumentOpenContext(ResourceMode.MEMORY, operation, true);
        var first = preview(List.of("first"));
        var last = preview(List.of("last"));
        context.publishPreview(first);
        context.publishPreview(last);
        assertSame(last, context.preview());
        assertEquals(ResourceMode.MEMORY, context.resourceMode());
        operation.requestCancellation();
        assertNull(context.preview());
        assertThrows(InterruptedIOException.class, () -> context.publishPreview(first));
    }

    @Test void workerReconciliationUsesFinalEncodingAndKeepsSurrogateBoundaries() throws Exception {
        String line = "😀".repeat(DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT / 2 + 2);
        var source = ImmutableLineSources.fromStrings(List.of(line));
        var load = DocumentLoad.fromSource(resource(), source,
            DocumentFileMetadata.canonical(StandardCharsets.UTF_8, BomKind.NONE, "\n", 1), null,
            SaveDisposition.CREATE_NEW);
        var reconciled = DocumentOpenPreview.fromLoaded(load, preview(List.of("old")), StorageOperation.untracked());
        assertTrue(reconciled.reconciled());
        assertTrue(reconciled.changed());
        assertFalse(reconciled.provisionalEncoding());
        assertTrue(reconciled.headTruncated());
        assertTrue(reconciled.tailTruncated());
        assertEquals(DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT, reconciled.headLines().getFirst().length());
        assertEquals(line.substring(0, DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT), reconciled.headLines().getFirst());
        assertEquals(line.substring(line.length() - DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT), reconciled.tailLines().getFirst());
    }

    @Test void residentLongLineReconciliationSlicesUnicodeWithoutBuildingWholeLineBlockTrees() throws Exception {
        int limit = DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT;
        String line = "a" + "😀".repeat(limit * 2) + "b";
        var load = new DocumentLoad(resource(), List.of(line),
            DocumentFileMetadata.canonical(StandardCharsets.UTF_8, BomKind.NONE, "\n", 1), null,
            SaveDisposition.CREATE_NEW);
        var before = ImmutableText.work();

        var reconciled = DocumentOpenPreview.fromLoaded(load, preview(List.of("old")), StorageOperation.untracked());

        var after = ImmutableText.work();
        assertEquals(line.substring(0, limit - 1), reconciled.headLines().getFirst());
        assertEquals(line.substring(line.length() - limit + 1), reconciled.tailLines().getFirst());
        assertTrue(reconciled.headTruncated());
        assertTrue(reconciled.tailTruncated());
        assertEquals(before.copiedCodeUnits(), after.copiedCodeUnits(), "Preview must not copy a whole resident line into a rope");
        assertEquals(before.allocatedNodes(), after.allocatedNodes(), "Preview must not build the resident line's block tree");
    }

    private static DocumentResource resource() {
        return new DocumentResource() {
            @Override public ResourceId id() { return new ResourceId() { @Override public String provider() { return "preview-test"; } }; }
            @Override public String displayName() { return "preview"; }
            @Override public String nameHint() { return "preview"; }
            @Override public DocumentStorage storage() { throw new AssertionError("reconciliation cannot access storage"); }
        };
    }

    private static DocumentOpenPreview preview(List<String> head) {
        return new DocumentOpenPreview(head, List.of(), false, false, "UTF-8", true, 10, false, false);
    }
}
