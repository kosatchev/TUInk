package dev.tuiframe.explorer.file;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplorerCopyToHistoryTest {
    @TempDir Path directory;

    @Test void undoRedoPreservesTheExplicitDestinationEvenWhenTheOriginalBasenameIsOccupied() throws Exception {
        var files = new ExplorerFileService();
        var operations = new ExplorerOperations(ExplorerOperations.Access.MANAGE_FILES, files);
        Path source = Files.writeString(directory.resolve("source.bin"), "copied bytes");
        Path parent = Files.createDirectory(directory.resolve("attachments"));
        Path occupied = Files.writeString(parent.resolve("source.bin"), "foreign bytes");
        Path chosen = parent.resolve("source (2).bin");
        var copied = operations.copyTo(files.inspect(source), chosen);
        assertTrue(copied.succeeded(), () -> String.valueOf(copied.failure()));
        assertTrue(operations.canUndo());
        assertTrue(operations.undo().succeeded());
        assertFalse(Files.exists(chosen));
        assertEquals("foreign bytes", Files.readString(occupied));

        var redone = operations.redo();

        assertTrue(redone.succeeded(), () -> String.valueOf(redone.failure()));
        assertEquals(chosen, redone.destination());
        assertEquals("copied bytes", Files.readString(chosen));
        assertEquals("foreign bytes", Files.readString(occupied));
        assertTrue(operations.undo().succeeded(), "A replay must retain the newly published copy identity");
        assertEquals("copied bytes", Files.readString(source));
    }

    @Test void redoStillRequiresTheCapturedSourceBytesWithEqualSizeAndRestoredMtime() throws Exception {
        var files = new ExplorerFileService();
        var operations = new ExplorerOperations(ExplorerOperations.Access.MANAGE_FILES, files);
        Path source = Files.writeString(directory.resolve("source.txt"), "before");
        Path chosen = directory.resolve("chosen.txt");
        var original = files.inspect(source);
        assertTrue(operations.copyTo(original, chosen).succeeded());
        assertTrue(operations.undo().succeeded());
        Files.writeString(source, "edited"); Files.setLastModifiedTime(source, original.modified());

        var redone = operations.redo();

        assertFalse(redone.succeeded()); assertFalse(redone.destinationPublished());
        assertFalse(Files.exists(chosen));
        assertEquals("edited", Files.readString(source));
        assertTrue(operations.canRedo());
    }

    @Test void aPartialPublishedCopyReturnsItsRealReceiptAndEndsEarlierFileHistory() throws Exception {
        var files = new ExplorerFileService(new ExplorerFileService.MoveObserver() {
            @Override public void published(Path source, Path destination) throws IOException {
                throw new IOException("Synthetic failure after publication");
            }
        });
        var operations = new ExplorerOperations(ExplorerOperations.Access.MANAGE_FILES, files);
        var previous = operations.perform(ExplorerFileService.Action.CREATE_FILE, null, directory, "earlier.txt");
        assertTrue(previous.succeeded()); assertTrue(operations.canUndo());
        Path source = Files.writeString(directory.resolve("source.bin"), "copied bytes");
        Path destination = directory.resolve("chosen.bin");

        var partial = operations.copyTo(files.inspect(source), destination);

        assertFalse(partial.succeeded()); assertTrue(partial.destinationPublished()); assertTrue(partial.partiallyChanged());
        assertEquals(destination, partial.destination());
        assertEquals("copied bytes", Files.readString(destination));
        assertEquals("copied bytes", Files.readString(source));
        assertFalse(operations.canUndo()); assertFalse(operations.canRedo());
        assertTrue(operations.historyBarrier().contains("partial"));
        assertTrue(Files.exists(previous.destination()), "A failed later operation cannot silently undo an earlier result");
    }

    @Test void readOnlyAccessRefusesAnExplicitCopyWithoutCreatingHistoryOrAFile() throws Exception {
        var files = new ExplorerFileService();
        var operations = new ExplorerOperations(ExplorerOperations.Access.READ_ONLY, files);
        Path source = Files.writeString(directory.resolve("source.bin"), "source");
        Path chosen = directory.resolve("chosen.bin");
        var refused = operations.copyTo(files.inspect(source), chosen);
        assertFalse(refused.succeeded()); assertFalse(refused.destinationPublished());
        assertFalse(Files.exists(chosen)); assertFalse(operations.canUndo()); assertFalse(operations.busy());
    }
}
