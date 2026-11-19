package dev.tuiframe.explorer.file;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplorerCopyToTest {
    @TempDir Path directory;

    @Test void copiesToAChosenFreeNameWithoutChangingEitherTheSourceOrAnExistingDestination() throws Exception {
        var service = new ExplorerFileService();
        Path source = Files.write(directory.resolve("image.bin"), new byte[] {0, 1, (byte) 255, 10});
        Path existing = Files.writeString(directory.resolve("image (2).bin"), "keep this");
        var target = service.inspect(source);
        var refused = service.copyTo(target, existing);
        assertFalse(refused.succeeded()); assertFalse(refused.destinationPublished());
        assertEquals("keep this", Files.readString(existing));

        Path destination = directory.resolve("image (3).bin");
        var copied = service.copyTo(target, destination);
        assertTrue(copied.succeeded()); assertTrue(copied.destinationPublished());
        assertEquals(destination, copied.destination());
        assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(destination));
        assertEquals("keep this", Files.readString(existing));
    }

    @Test void aCopyCannotRecursivelyPublishInsideItsOwnSourceDirectory() throws Exception {
        var service = new ExplorerFileService();
        Path source = Files.createDirectory(directory.resolve("source"));
        Files.writeString(source.resolve("note.txt"), "retain");
        var result = service.copyTo(service.inspect(source), source.resolve("nested"));
        assertFalse(result.succeeded()); assertFalse(result.destinationPublished());
        assertFalse(Files.exists(source.resolve("nested")));
        assertEquals("retain", Files.readString(source.resolve("note.txt")));
    }

    @Test void changedSourceDuringStagingDoesNotPublishTheChosenDestination() throws Exception {
        Path source = Files.writeString(directory.resolve("source.txt"), "original");
        var service = new ExplorerFileService(new ExplorerFileService.MoveObserver() {
            @Override public void copied(Path original, Path staging) throws java.io.IOException {
                Files.writeString(original, "changed while staging");
            }
        });
        Path destination = directory.resolve("chosen.txt");
        var result = service.copyTo(service.inspect(source), destination);
        assertFalse(result.succeeded()); assertFalse(result.destinationPublished());
        assertFalse(Files.exists(destination));
        assertEquals("changed while staging", Files.readString(source));
    }
}
