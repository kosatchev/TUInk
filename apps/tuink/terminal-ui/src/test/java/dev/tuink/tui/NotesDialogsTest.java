package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.style.CellStyle;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NotesDialogsTest {
    private static final Rect VIEWPORT = new Rect(0, 0, 90, 28);

    @Test void newNoteRoutesTypingAndReturnsAnImmutableDraftWithItsScopeDefaults() {
        var state = NotesDialogs.State.newNote("Work/Java", true);
        NotesDialogs.place(state, VIEWPORT).handle(new TextInput("A title"), null, this);
        var result = click(state, NotesDialogs.Target.APPLY);
        assertEquals(NotesDialogs.Kind.APPLY, result.kind());
        assertEquals("A title", result.draft().title());
        assertEquals(List.of("Work/Java"), result.draft().tags());
        assertTrue(result.draft().favorite());
        state.title.set("Later edit");
        assertEquals("A title", result.draft().title());
        assertThrows(UnsupportedOperationException.class, () -> result.draft().tags().clear());
    }

    @Test void tagInputPreservesCommaQuotesCaseAndHierarchyAndRejectsBrokenLevels() {
        var tags = List.of("Work/Java", "Java", "java", "a,b", "A \"quote\"");
        assertEquals(tags, NotesDialogs.parseTags(NotesDialogs.tagText(tags)));
        assertEquals(List.of("Java"), NotesDialogs.parseTags("Java, Java"));
        var state = NotesDialogs.State.newNote("", false);
        state.tags.set("Work//Java");
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.APPLY).kind());
        assertNotNull(state.error);
        state.tags.set("\"not closed");
        assertNotNull(state.validationError());
        assertEquals(NotesDialogs.Kind.CANCEL, NotesDialogs.place(state, VIEWPORT)
            .handle(KeyStroke.of(KeyStroke.Key.ESCAPE), null, this).kind());
        assertEquals("\"not closed", state.tags.text(), "Cancel does not mutate the source or silently repair its draft");
    }

    @Test void editingOneDirectoryDoesNotAcknowledgeARejectedEditInTheOther() {
        var state = NotesDialogs.State.settings("notes", "attachments", true);
        var placed = NotesDialogs.place(state, VIEWPORT);
        placed.handle(new TextInput("x".repeat(16_384)), null, this);
        placed.handle(KeyStroke.of(KeyStroke.Key.TAB), null, this);
        placed.handle(new TextInput("2"), null, this);
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.APPLY).kind());
        assertEquals(NotesDialogs.Target.NOTES_DIRECTORY, state.focus.focused().orElseThrow());
        placed.handle(new TextInput("2"), null, this);
        var saved = click(state, NotesDialogs.Target.APPLY);
        assertEquals(NotesDialogs.Kind.APPLY, saved.kind());
        assertEquals("notes2", saved.draft().notesDirectory());
        assertEquals("attachments2", saved.draft().attachmentsDirectory());
    }

    @Test void settingsRejectAbsoluteAndEscapingDirectoriesWithoutDoingFilesystemWork() {
        var state = NotesDialogs.State.settings(".", "attachments", true);
        assertNull(state.validationError());
        state.notesDirectory.set("../outside");
        assertNotNull(state.validationError());
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.APPLY).kind());
        state.notesDirectory.set("/outside");
        assertNotNull(state.validationError());
        state.notesDirectory.set("notes/subdir");
        var result = click(state, NotesDialogs.Target.APPLY);
        assertEquals(NotesDialogs.Kind.APPLY, result.kind());
        assertEquals("notes/subdir", result.draft().notesDirectory());
        assertTrue(result.draft().automatic());
    }

    @Test void rejectedPropertiesCannotBeAppliedByOpeningAttachments() {
        var state = NotesDialogs.State.properties("Title", "Java", false, false, List.of(), Instant.EPOCH, Instant.EPOCH);
        var placed = NotesDialogs.place(state, VIEWPORT);
        placed.handle(new PasteEvent("partial", true), null, this);
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.ATTACHMENTS).kind());
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.APPLY).kind());
        assertEquals(NotesDialogs.Kind.CANCEL, click(state, NotesDialogs.Target.CANCEL).kind());
    }

    @Test void rejectedAttachmentPathBlocksOnlyAddingFiles() {
        var state = NotesDialogs.State.attachments(List.of(new NotesDialogs.Attachment("other.png", true)));
        state.file.set("old.png");
        var placed = NotesDialogs.place(state, VIEWPORT);
        state.focus.focus(placed.scope(), NotesDialogs.Target.FILE);
        state.file.selectAll();
        placed.handle(new PasteEvent("partial", true), null, this);
        assertEquals(NotesDialogs.Kind.OPEN_ATTACHMENT, click(state, NotesDialogs.Target.OPEN).kind());
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.ADD).kind());
        assertEquals(NotesDialogs.Target.FILE, state.focus.focused().orElseThrow());
        placed.handle(new TextInput("new.png"), null, this);
        assertEquals("new.png", click(state, NotesDialogs.Target.ADD).attachment());
    }

    @Test void propertyDraftRetainsAttachmentsAndDatesAreDisplayOnly() {
        Instant created = Instant.parse("2020-01-01T00:00:00Z");
        var state = NotesDialogs.State.properties("Title", "Java", false, true, List.of("a.png"), created, created);
        var result = click(state, NotesDialogs.Target.ATTACHMENTS);
        assertEquals(NotesDialogs.Kind.ATTACHMENTS, result.kind());
        assertEquals(List.of("a.png"), result.draft().attachments());
        assertTrue(result.draft().deleted());
        assertEquals(created, state.created);
        state.editable = false;
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.APPLY).kind());
        assertEquals(NotesDialogs.Kind.CANCEL, click(state, NotesDialogs.Target.CANCEL).kind());
    }

    @Test void folderSettingsNameTheFutureAutomaticOpeningBehaviorAndKeepItsDraftLocal() {
        var state = NotesDialogs.State.settings("notes", "attachments", true);
        var cells = new CellBuffer(VIEWPORT.height(), VIEWPORT.width());
        NotesDialogs.place(state, VIEWPORT).paint(new Canvas(cells), role -> CellStyle.DEFAULT);
        var visible = new StringBuilder();
        for (int row = 0; row < cells.rows(); row++) for (int col = 0; col < cells.cols(); col++)
            visible.append(cells.get(row, col).grapheme());
        assertTrue(visible.toString().contains("Open this folder in Notes automatically"));
        click(state, NotesDialogs.Target.AUTOMATIC);
        assertFalse(state.automatic);
        assertFalse(click(state, NotesDialogs.Target.APPLY).draft().automatic());
    }

    @Test void multilineYamlValuesStayInTheDraftAndCannotBeSilentlyAppliedAsEmptyFields() {
        String title = "First\nSecond", tags = NotesDialogs.tagText(List.of("Work/Java", "Line\nTag"));
        var state = NotesDialogs.State.properties(title, tags, false, false, List.of(), null, null);
        assertEquals(title, state.title.text()); assertEquals(tags, state.tags.text());
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.APPLY).kind()); assertNotNull(state.error);
        assertEquals(title, state.title.text()); assertEquals(tags, state.tags.text());
    }

    @Test void unavailableAttachmentsStayVisibleAndCanBeRemovedWithoutDeletingFiles() {
        var state = NotesDialogs.State.attachments(List.of(new NotesDialogs.Attachment("missing.png", false)));
        assertEquals(NotesDialogs.Kind.NONE, click(state, NotesDialogs.Target.OPEN).kind());
        var removed = click(state, NotesDialogs.Target.REMOVE);
        assertEquals(NotesDialogs.Kind.REMOVE_ATTACHMENT, removed.kind());
        assertEquals("missing.png", removed.attachment());
        assertEquals(List.of("missing.png"), state.draft().attachments(), "The UI returns an intent; only its owner applies accepted metadata edits");
        state.setAttachments(List.of(new NotesDialogs.Attachment("exists.png", true)));
        assertEquals("exists.png", click(state, NotesDialogs.Target.OPEN).attachment());
        state.file.set("/tmp/source.png");
        var add = click(state, NotesDialogs.Target.ADD);
        assertEquals(NotesDialogs.Kind.ADD_ATTACHMENT, add.kind());
        assertEquals("/tmp/source.png", add.attachment());
    }

    @Test void everyCompactModalKeepsCancelVisibleAndKeyboardAccessible() {
        for (int width : new int[] {1, 5, 16, 40}) for (int height : new int[] {2, 4, 7}) {
            var state = NotesDialogs.State.newNote("Draft", "Java", false);
            var placement = NotesDialogs.place(state, new Rect(0, 0, width, height));
            assertNotNull(placement.compact());
            var target = placement.scope().target(NotesDialogs.Target.CANCEL).orElseThrow();
            assertTrue(placement.bounds().contains(target.placement().bounds()));
            placement.paint(new Canvas(new CellBuffer(height, width)), role -> CellStyle.DEFAULT);
            assertEquals(NotesDialogs.Kind.CANCEL, placement.handle(KeyStroke.of(KeyStroke.Key.ESCAPE), null, this).kind());
            assertEquals("Draft", state.title.text());
        }
    }

    @Test void pasteCannotConfirmOrDismissPermanentDeletion() {
        var state = NotesDialogs.State.delete("Draft", "/vault/draft.md");
        var placed = NotesDialogs.place(state, VIEWPORT);
        for (var button : List.of(NotesDialogs.Target.CANCEL, NotesDialogs.Target.APPLY)) {
            state.focus.focus(placed.scope(), button);
            assertEquals(NotesDialogs.Kind.NONE, placed.handle(new PasteEvent("partial", true), null, this).kind());
            assertEquals(button, state.focus.focused().orElseThrow());
            assertNull(state.error);
        }
        assertEquals(NotesDialogs.Kind.APPLY, placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this).kind());
    }

    @Test void permanentDeletionStartsOnCancelAndShowsTheCapturedNameAndScrollablePath() {
        String path = "/vault/" + "long-directory/".repeat(24) + "specific-note.md";
        var state = NotesDialogs.State.delete("Captured note", path);
        var placed = NotesDialogs.place(state, VIEWPORT);
        assertEquals(NotesDialogs.Target.CANCEL, state.focus.focused().orElseThrow());
        assertEquals(NotesDialogs.Kind.CANCEL, placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this).kind());
        assertTrue(placed.scope().target(NotesDialogs.Target.TITLE).isEmpty(), "The deletion target is displayed, never editable");
        assertEquals(NotesDialogs.Kind.APPLY, click(state, NotesDialogs.Target.APPLY).kind());
        placed = NotesDialogs.place(state, VIEWPORT);
        state.focus.focus(placed.scope(), NotesDialogs.Target.PATH);
        placed.handle(KeyStroke.of(KeyStroke.Key.END), null, this);
        placed = NotesDialogs.place(state, VIEWPORT);
        var screen = new CellBuffer(VIEWPORT.height(), VIEWPORT.width());
        placed.paint(new Canvas(screen), role -> CellStyle.DEFAULT);
        StringBuilder visible = new StringBuilder();
        for (int row = 0; row < screen.rows(); row++) for (int column = 0; column < screen.cols(); column++)
            visible.append(screen.get(row, column).grapheme());
        assertTrue(visible.toString().contains("Captured note"));
        assertTrue(visible.toString().contains("specific-note.md"), "A long target path remains reviewable by keyboard scrolling");
    }

    private NotesDialogs.Action click(NotesDialogs.State state, NotesDialogs.Target id) {
        var placed = NotesDialogs.place(state, VIEWPORT);
        Rect target = placed.scope().target(id).orElseThrow().placement().bounds();
        return placed.handle(new PointerEvent(target.y(), target.x() + Math.min(1, Math.max(0, target.width() - 1)),
            PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()), null, this);
    }
}
