package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesSaveWarningIntegrationTest {
    @TempDir Path directory;

    @Test void invalidYamlSavesTheExactDirtySourceAndKeepsItsWarningVisibleAfterTheReceipt() throws Exception {
        Path root = Files.createDirectory(directory.resolve("vault"));
        var vault = VaultConfiguration.defaults(root);
        VaultConfiguration.create(vault, StorageOperation.untracked());
        var original = List.of("---", "title: [unclosed", "---", "# Raw note", "body");
        assertFalse(NoteDocument.parse(String.join("\n", original), "broken.md").editableMetadata());

        try (var window = new EditorWindowFixture(vault.notesRoot(), "broken.md", false, original)) {
            window.resize(40, 110);
            window.controller.openFolder(root);
            window.await(() -> window.ui.sidebar.notesMode() && window.ui.notesAvailable
                && window.ui.sidebar.notes.rows().stream().map(item -> item.value().note())
                    .anyMatch(note -> note != null && note.path().equals(window.document) && !note.warning().contains("Updating")));
            var source = window.active();
            if (window.ui.sidebar.focused) window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            window.event(new TextInput(" dirty draft"));
            assertTrue(source.state().isDirty());
            List<String> draft = source.tabSession().model().snapshotLines();
            long draftRevision = source.tabSession().model().revision();
            String raw = String.join("\n", draft);
            assertFalse(raw.contains("modified:"));

            window.event(KeyStroke.of(KeyStroke.Key.S, KeyStroke.Modifier.CTRL));
            window.await(() -> !source.state().isDirty() && !window.documentIo.busy());
            // Exercise subsequent frames as well as the frame accepting the terminal Saved receipt.
            window.frame(); window.frame();

            assertArrayEquals(raw.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(window.document));
            assertEquals(draft, source.tabSession().model().snapshotLines());
            assertEquals(draftRevision, source.tabSession().model().revision(), "Skipping invalid YAML must not add a hidden metadata edit");
            assertSame(source.documentSession(), window.active().documentSession());
            assertNotNull(window.notification.message);
            assertTrue(window.notification.message.startsWith("Saved"), window.notification.message);
            assertTrue(window.notification.message.contains("Automatic modified date skipped"), window.notification.message);
            assertTrue(window.notification.message.contains("raw Save remains available"), window.notification.message);
            assertTrue(window.notification.requiresAttention());
            assertFalse(window.notification.isError());
            assertTrue(IntStream.range(0, window.height).mapToObj(window::screenRow)
                .anyMatch(row -> row.contains("Automatic modified date skipped")), "The terminal frame must paint the retained warning");
        }
    }
}
