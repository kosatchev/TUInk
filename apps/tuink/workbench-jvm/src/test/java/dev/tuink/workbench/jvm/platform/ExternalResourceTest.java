package dev.tuink.workbench.jvm.platform;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.workbench.jvm.notes.NotesFileWorkflow;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExternalResourceTest {
    @TempDir Path root;
    @Test void admittedAttachmentUsesThePortWithItsExactNativePath() throws Exception {
        var arguments = new ArrayList<List<String>>(); var config = new VaultConfiguration(root, "notes", "attachments", true);
        Files.createDirectories(config.attachmentsRoot()); Path file = config.attachmentsRoot().resolve("Пример ; space.txt"); Files.writeString(file, "data");
        assertEquals(file, NotesFileWorkflow.openAttachment(config, file.getFileName().toString(), new XdgResourceOpener(arguments::add)));
        assertEquals(List.of(List.of("xdg-open", file.toString())), arguments);
    }
    @Test void missingOrOutsideAttachmentNeverReachesTheExternalOpener() throws Exception {
        var config = new VaultConfiguration(root, "notes", "attachments", true); var opened = new ArrayList<java.net.URI>();
        assertThrows(IOException.class, () -> NotesFileWorkflow.openAttachment(config, "missing.txt", opened::add));
        assertThrows(IOException.class, () -> NotesFileWorkflow.openAttachment(config, "../outside.txt", opened::add)); assertTrue(opened.isEmpty());
    }
}
