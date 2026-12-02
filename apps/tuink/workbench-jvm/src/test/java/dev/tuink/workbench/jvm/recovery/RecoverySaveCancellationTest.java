package dev.tuink.workbench.jvm.recovery;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.Position;
import dev.tuink.core.RecoverySnapshot;
import dev.tuink.core.ViewportState;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecoverySaveCancellationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationBeforeMetadataPublicationPreservesTheCommittedDraftAndPrunesUnpublishedPayload(boolean segmented)
        throws Exception {
        var operation = StorageOperation.untracked();
        var cancelOnText = new boolean[1];
        var files = new RecoveryStore.PublicationFiles() {
            @Override public void publish(Path staged, Path target) throws IOException {
                RecoveryStore.PublicationFiles.super.publish(staged, target);
                if (cancelOnText[0] && target.toString().endsWith(".txt"))
                    assertTrue(operation.requestCancellation(), "metadata fence has not been crossed");
            }
        };
        try (var store = new RecoveryStore(directory, files)) {
            store.save("draft", snapshot("before", segmented));
            byte[] metadata = Files.readAllBytes(directory.resolve("draft.meta.properties"));
            long filesBefore;
            try (var paths = Files.walk(directory)) { filesBefore = paths.count(); }
            cancelOnText[0] = true;
            assertThrows(InterruptedIOException.class, () -> store.save("draft", snapshot("after", segmented), operation));
            assertFalse(operation.publishing());
            assertArrayEquals(metadata, Files.readAllBytes(directory.resolve("draft.meta.properties")));
            assertEquals(List.of("before"), RecoverySegmentsTest.workerLines(store.loadAll().entries().getFirst().snapshot().source()));
            try (var paths = Files.walk(directory)) { assertEquals(filesBefore, paths.count()); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationLosingToMetadataPublicationCannotRemoveTheNewAuthoritativePayload(boolean segmented) throws Exception {
        var operation = StorageOperation.untracked();
        var cancelOnMetadata = new boolean[1];
        var files = new RecoveryStore.PublicationFiles() {
            @Override public void publish(Path staged, Path target) throws IOException {
                if (cancelOnMetadata[0] && target.toString().endsWith(".meta.properties"))
                    assertFalse(operation.requestCancellation(), "publication already won the shared fence");
                RecoveryStore.PublicationFiles.super.publish(staged, target);
            }
        };
        try (var store = new RecoveryStore(directory, files)) {
            store.save("draft", snapshot("before", segmented));
            cancelOnMetadata[0] = true;
            store.save("draft", snapshot("after", segmented), operation);
            assertTrue(operation.publishing());
            assertFalse(operation.cancelled());
            assertEquals(List.of("after"), RecoverySegmentsTest.workerLines(store.loadAll().entries().getFirst().snapshot().source()));
        }
    }

    private static RecoverySnapshot snapshot(String text, boolean segmented) throws IOException {
        var source = segmented ? new RecoverySegmentsTest.CountingSource(text)
            : ImmutableLineSources.fromStrings(List.of(text));
        return RecoverySnapshot.fromSourceForRead(source, new Position(0, 0), new ViewportState(0, 0, 0, 0),
            null, true, null, SaveDisposition.CREATE_NEW, DocumentFileMetadata.newDocument(1), null, null,
            StorageOperation.untracked());
    }
}
