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
    @Test void physicalHeadBoundariesSurviveStampingAndReconciliationOnlyWhileOffsetsStayValid() throws Exception {
        var preview = new DocumentOpenPreview(List.of("head"), List.of("tail"), true, true, "UTF-8", false,
            20, false, false, 4, List.of(16L), 1, DocumentOpenPreview.HeadBoundary.WITHIN_LINE);
        assertEquals(DocumentOpenPreview.HeadBoundary.WITHIN_LINE, preview.withSourceGeneration(9).headBoundary());
        var load = new DocumentLoad(resource(), List.of("head", "middle", "tail"),
            DocumentFileMetadata.newDocument(3), null, SaveDisposition.CREATE_NEW);
        var same = DocumentOpenPreview.fromLoaded(load, preview, StorageOperation.untracked(), new DocumentPreviewPolicy(1, 1));
        assertEquals(4, same.headEndByteOffset());
        assertEquals(preview.headBoundary(), same.headBoundary());
        var changed = DocumentOpenPreview.fromLoaded(load, preview, StorageOperation.untracked());
        assertEquals(-1, changed.headEndByteOffset());
        assertEquals(DocumentOpenPreview.HeadBoundary.UNKNOWN, changed.headBoundary());
        assertThrows(IllegalArgumentException.class, () -> new DocumentOpenPreview(List.of("head"), List.of(), true, true,
            "UTF-8", false, 20, false, false, -1, List.of(), 1, DocumentOpenPreview.HeadBoundary.WITHIN_LINE));
    }
    @Test void previewIsDefensiveAndEnforcesLogicalTextAndBothBounds() {
        var lines = new ArrayList<>(List.of("head"));
        var preview = preview(lines);
        lines.set(0, "changed");
        assertEquals(List.of("head"), preview.headLines());
        assertThrows(UnsupportedOperationException.class, () -> preview.headLines().add("another"));
        assertThrows(IllegalArgumentException.class, () -> preview(List.of("line\nnext")));
        assertThrows(IllegalArgumentException.class, () -> preview(List.of("\ud800")));
        assertThrows(IllegalArgumentException.class,
            () -> preview(java.util.Collections.nCopies(DocumentOpenPreview.MAX_LINES + 1, "")));
        assertThrows(IllegalArgumentException.class,
            () -> preview(List.of("x".repeat(DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT + 1))));
    }

    @Test void perOpenMailboxHasNoQueueAndCancellationHidesAResidentPreview() throws Exception {
        var operation = new StorageOperation(StorageOperation.Phase.STAGING);
        var context = new DocumentOpenContext(ResourceMode.MEMORY, operation, true);
        var first = preview(List.of("first")).withSourceGeneration(context.generation());
        var last = preview(List.of("last")).withSourceGeneration(context.generation());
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
        var reconciled = DocumentOpenPreview.fromLoaded(load, preview(List.of("old")).withSourceGeneration(7), StorageOperation.untracked());
        assertEquals(7, reconciled.sourceGeneration());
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

    @Test void publicationStampsOneGenerationWithoutMutatingEarlierPreviewValues() throws Exception {
        var context = new DocumentOpenContext(ResourceMode.AUTO, StorageOperation.untracked(), true);
        var unknown = preview(List.of("bounded"));
        assertEquals(0, unknown.sourceGeneration());
        context.generation(7);
        context.publishPreview(unknown);
        var first = context.preview();
        assertEquals(7, first.sourceGeneration());
        assertEquals(0, unknown.sourceGeneration());
        context.publishPreview(first);
        assertSame(first, context.preview(), "already-stamped immutable values keep their mailbox identity");
        context.generation(8);
        context.publishPreview(first);
        assertEquals(8, context.preview().sourceGeneration());
        assertEquals(7, first.sourceGeneration());
        assertEquals(first.headLines(), context.preview().headLines());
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
