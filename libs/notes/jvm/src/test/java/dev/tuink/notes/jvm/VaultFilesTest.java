package dev.tuink.notes.jvm;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.tuiframe.explorer.file.ExplorerFileService;
import dev.tuiframe.explorer.file.ExplorerOperations;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.storage.jvm.FileBaseline;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VaultFilesTest {
    @TempDir Path root;

    @Test void creationPublishesCompleteMarkdownWithOneInitializationInstantAndFreeNames() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        Instant intentTime = Instant.parse("2026-11-13T12:34:56.123456789Z");
        var first = VaultFiles.createNote(configuration, "Java / Tools", List.of("Code/Java"), true, intentTime, StorageOperation.untracked());
        String original = Files.readString(first.path());
        var second = VaultFiles.createNote(configuration, "Java / Tools", List.of(), false, intentTime, StorageOperation.untracked());
        assertEquals(configuration.notesRoot(), first.path().getParent());
        assertNotEquals(first.path(), second.path());
        assertEquals(original, Files.readString(first.path()));
        assertTrue(second.path().getFileName().toString().contains("(2)"));
        var parsed = NoteDocument.parse(original, first.path().getFileName().toString());
        assertEquals("Java / Tools", parsed.metadata().title());
        assertEquals(List.of("Code/Java"), parsed.metadata().tags());
        assertTrue(parsed.metadata().favorited()); assertFalse(parsed.metadata().deleted());
        assertEquals(intentTime.truncatedTo(ChronoUnit.MILLIS), parsed.metadata().created());
        assertEquals(parsed.metadata().created(), parsed.metadata().modified());
        assertEquals("Java / Tools", NoteDocument.parse(original.substring(parsed.bodyStart()), "body.md").effectiveTitle());
        assertEquals(FileBaseline.fromBytes(first.path(), Files.readAllBytes(first.path())), first.receipt().baseline());

        var untitled = VaultFiles.createNote(configuration, "", List.of(), false, intentTime, StorageOperation.untracked());
        var another = VaultFiles.createNote(configuration, " ", List.of(), false, intentTime, StorageOperation.untracked());
        assertEquals("Untitled.md", untitled.path().getFileName().toString());
        assertEquals("Untitled (2).md", another.path().getFileName().toString());
        assertEquals("Untitled (2)", NoteDocument.parse(Files.readString(another.path()), "ignored").metadata().title());
    }

    @Test void createdHeadingsDisplayTheLiteralTitleEvenWhenItIsOnlyMarkdownSyntax() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        for (String title : List.of("###", "<!-- draft -->", "[name](target.md)", "![image](image.png)",
                "*bold* and _italic_", "&amp; 🙂 \\path", "Title ###", "`code`", "---")) {
            var created = VaultFiles.createNote(configuration, title, List.of(), false, Instant.EPOCH, StorageOperation.untracked());
            var note = NoteDocument.parse(Files.readString(created.path()), "note.md");
            assertEquals(title, note.metadata().title());
            var body = NoteDocument.parse(note.raw().substring(note.bodyStart()), "body.md");
            assertEquals(dev.tuink.notes.TitleProjection.Origin.H1, body.titleProjection().origin(), title);
            assertEquals(title, body.effectiveTitle());
        }
    }

    @Test void cancelledCreationDoesNotPublishANote() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        var operation = StorageOperation.untracked(); operation.requestCancellation();
        assertThrows(InterruptedIOException.class, () -> VaultFiles.createNote(configuration, "Cancelled", List.of(), false,
            Instant.EPOCH, operation));
        try (var files = Files.list(configuration.notesRoot())) { assertEquals(0, files.count()); }
    }

    @Test void attachmentImportUsesTheSharedVerifiedCopyAndPreservesExistingNamesAndNoteText() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        Path source = Files.write(root.resolve("image.bin"), new byte[] {0, 1, (byte) 255});
        Path existing = Files.writeString(configuration.attachmentsRoot().resolve("image.bin"), "retain");
        var note = VaultFiles.createNote(configuration, "Note", List.of(), false, Instant.EPOCH, StorageOperation.untracked());
        String raw = Files.readString(note.path());
        var backend = new VaultFiles(new ExplorerFileService());

        var imported = backend.importAttachment(configuration, source, StorageOperation.untracked());

        assertTrue(imported.result().succeeded(), () -> String.valueOf(imported.result().failure()));
        assertTrue(imported.result().destinationPublished());
        assertEquals("image (2).bin", imported.name());
        assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(imported.path()));
        assertEquals("retain", Files.readString(existing));
        assertEquals(raw, Files.readString(note.path()), "The owner applies attachment metadata through ordinary document edits");
        assertFalse(Files.isSameFile(source, imported.path()), "The attachment is an independent copy");
    }

    @Test void permanentDeleteIsTrashOnlyAndReturnsTheSharedRemovalReceiptWithoutDeletingAttachments() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        Path attachment = Files.writeString(configuration.attachmentsRoot().resolve("retain.png"), "attachment");
        var note = VaultFiles.createNote(configuration, "Note", List.of(), false, Instant.EPOCH, StorageOperation.untracked());
        var backend = new VaultFiles(new ExplorerFileService());
        var active = VaultScanner.read(configuration, note.path(), StorageOperation.untracked()).entry();
        assertThrows(IOException.class, () -> backend.delete(configuration, active, StorageOperation.untracked()));
        assertTrue(Files.exists(note.path()));
        markDeleted(note.path());
        var deleted = VaultScanner.read(configuration, note.path(), StorageOperation.untracked()).entry();

        var receipt = backend.delete(configuration, deleted, StorageOperation.untracked());

        assertTrue(receipt.succeeded(), () -> String.valueOf(receipt.failure()));
        assertEquals(ExplorerFileService.Action.DELETE, receipt.action());
        assertTrue(receipt.removedPaths().contains(note.path()));
        assertFalse(Files.exists(note.path()));
        assertEquals("attachment", Files.readString(attachment));
    }

    @Test void byteIdenticalReplacementCannotInheritTheSelectedNotesDeleteAuthorization() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        var note = VaultFiles.createNote(configuration, "Note", List.of(), false, Instant.EPOCH, StorageOperation.untracked());
        markDeleted(note.path());
        var selected = VaultScanner.read(configuration, note.path(), StorageOperation.untracked()).entry();
        assumeTrue(selected.fileKey() != null, "The provider must expose file identity for this race");
        byte[] bytes = Files.readAllBytes(note.path());
        Path replacement = Files.write(root.resolve("replacement"), bytes);
        Files.move(replacement, note.path(), StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(note.path(), selected.modifiedTime());
        var backend = new VaultFiles(new ExplorerFileService());

        assertThrows(IOException.class, () -> backend.delete(configuration, selected, StorageOperation.untracked()));
        assertArrayEquals(bytes, Files.readAllBytes(note.path()));
    }

    @Test void attachmentCopiesShareTheFilesUndoRedoHistoryAndTheirChosenCollisionFreeName() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        var operations = new ExplorerOperations(ExplorerOperations.Access.MANAGE_FILES, new ExplorerFileService());
        operations.setProtectedRoot(root);
        var backend = new VaultFiles(operations);
        Path source = Files.writeString(root.resolve("image.bin"), "copy these bytes");
        Path occupied = Files.writeString(configuration.attachmentsRoot().resolve("image.bin"), "retain");
        var imported = backend.importAttachment(configuration, source, StorageOperation.untracked());
        assertTrue(imported.result().succeeded(), () -> String.valueOf(imported.result().failure()));
        assertEquals("image (2).bin", imported.name());
        assertEquals("Undo Copy", operations.undoLabel());

        assertTrue(operations.undo().succeeded());
        assertFalse(Files.exists(imported.path()));
        var redone = operations.redo();
        assertTrue(redone.succeeded(), () -> String.valueOf(redone.failure()));
        assertEquals(imported.path(), redone.destination());
        assertEquals("copy these bytes", Files.readString(imported.path()));
        assertEquals("retain", Files.readString(occupied));
        assertTrue(operations.undo().succeeded());
        assertEquals("copy these bytes", Files.readString(source));
    }

    @Test void sharedHistoryDeletionSetsTheSameBarrierAndRetainsUnrelatedAttachmentBytes() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        VaultConfiguration.create(configuration, StorageOperation.untracked());
        var operations = new ExplorerOperations(ExplorerOperations.Access.MANAGE_FILES, new ExplorerFileService());
        operations.setProtectedRoot(root);
        var backend = new VaultFiles(operations);
        Path source = Files.writeString(root.resolve("image.bin"), "retained attachment");
        var imported = backend.importAttachment(configuration, source, StorageOperation.untracked());
        assertTrue(imported.result().succeeded()); assertTrue(operations.canUndo());
        var note = VaultFiles.createNote(configuration, "Delete this", List.of(), false, Instant.EPOCH, StorageOperation.untracked());
        markDeleted(note.path());
        var selected = VaultScanner.read(configuration, note.path(), StorageOperation.untracked()).entry();

        var deleted = backend.delete(configuration, selected, StorageOperation.untracked());

        assertTrue(deleted.succeeded(), () -> String.valueOf(deleted.failure()));
        assertTrue(deleted.removedPaths().contains(note.path()));
        assertFalse(operations.canUndo()); assertFalse(operations.canRedo());
        assertEquals("Deletion cannot be undone", operations.historyBarrier());
        assertEquals("retained attachment", Files.readString(imported.path()));
        assertEquals("retained attachment", Files.readString(source));
    }

    @Test void bothBackendConstructorsRequireTheirExplicitFileServiceOwner() {
        assertThrows(NullPointerException.class, () -> new VaultFiles((ExplorerFileService) null));
        assertThrows(NullPointerException.class, () -> new VaultFiles((ExplorerOperations) null));
    }

    private static void markDeleted(Path path) throws Exception {
        String raw = Files.readString(path); var document = NoteDocument.parse(raw, path.getFileName().toString());
        NoteMetadata metadata = document.metadata();
        Files.writeString(path, document.patch(new NoteMetadata(metadata.title(), metadata.tags(), metadata.created(), metadata.modified(),
            metadata.favorited(), true, metadata.attachments())).applyTo(raw));
    }
}
