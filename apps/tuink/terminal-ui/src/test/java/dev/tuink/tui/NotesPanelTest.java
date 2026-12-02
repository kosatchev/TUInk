package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.FocusContext;
import dev.tuiframe.widget.FocusSpace;
import dev.tuiframe.widget.WidgetState;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NotesPanelTest {
    private static final Rect BOUNDS = new Rect(0, 0, 80, 30);
    private static final FocusContext FOCUS = new FocusContext(true, true, FocusSpace.root(BOUNDS));

    @Test void rootOrderAndCountersStayIndependentOfExpansionSortAndDuplicateReferences() {
        var panel = new NotesPanel();
        var a = note("a", List.of("Work/Java", "Work/JVM"), true, false);
        var deleted = note("deleted", List.of("Trash only"), true, true);
        panel.update(List.of(a, a, note("b", List.of(), false, false), deleted), true, "");
        assertEquals(List.of("All notes (2)", "Favorite (1)", "Tags (3)", "Trash (1)"), roots(panel));
        panel.command(NotesPanel.Command.SORT_TITLE);
        panel.command(NotesPanel.Command.REVERSE);
        panel.command(NotesPanel.Command.TOGGLE_DATES);
        assertEquals(List.of("All notes (2)", "Favorite (1)", "Tags (3)", "Trash (1)"), roots(panel));
        assertFalse(panel.rows().stream().anyMatch(row -> row.label().contains("Trash only")));
    }

    @Test void choosingAGroupSetsTheScopeAndOpeningANotePreservesIt() {
        var panel = new NotesPanel();
        var a = note("a", List.of("Java"), true, false);
        panel.update(List.of(a), true, "");
        assertEquals(NotesPanel.Kind.SCOPE_CHANGED, click(panel, "group:FAVORITE", PointerEvent.Button.LEFT).kind());
        key(panel, KeyStroke.Key.ENTER);
        assertEquals(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""), panel.scope());
        click(panel, "group:ALL:note:" + a.path(), PointerEvent.Button.LEFT);
        var opened = key(panel, KeyStroke.Key.ENTER);
        assertEquals(NotesPanel.Kind.OPEN, opened.kind());
        assertEquals(a.path(), opened.path());
        assertEquals(dev.tuink.notes.NoteGroups.Group.FAVORITE, opened.scope().group());
    }

    @Test void contextMenuCapturesItsNoteAcrossCatalogChangesAndEscapeDoesNotOpenIt() {
        var panel = new NotesPanel(); var a = note("a", List.of(), false, false);
        panel.update(List.of(a), true, "");
        click(panel, "group:ALL:note:" + a.path(), PointerEvent.Button.RIGHT);
        assertTrue(panel.menuOpen());
        panel.update(List.of(note("other", List.of(), false, false)), true, "");
        var opened = key(panel, KeyStroke.Key.ENTER);
        assertEquals(a.path(), opened.path(), "A catalog reorder cannot redirect an already opened context menu");
        assertFalse(panel.menuOpen());
        click(panel, "group:ALL", PointerEvent.Button.RIGHT);
        assertEquals(NotesPanel.Kind.NONE, key(panel, KeyStroke.Key.ESCAPE).kind());
        assertFalse(panel.menuOpen());
    }

    @Test void restoringPresentationKeepsSelectionExpansionAndScopeWithoutRetainingTheOldCatalog() {
        var panel = new NotesPanel(); var a = note("a", List.of("Java"), false, false);
        panel.update(List.of(a), false, "one inaccessible file");
        click(panel, "group:TAGS", PointerEvent.Button.LEFT); key(panel, KeyStroke.Key.ENTER);
        click(panel, "tag:Java", PointerEvent.Button.LEFT); key(panel, KeyStroke.Key.ENTER);
        var preferences = panel.preferences();
        var restored = new NotesPanel(); restored.update(List.of(a), true, ""); restored.restore(preferences);
        assertEquals(panel.scope(), restored.scope());
        assertEquals(panel.preferences().selectedKey(), restored.preferences().selectedKey());
        assertTrue(panel.status().contains("incomplete"));
        assertFalse(restored.status().contains("incomplete"));
    }

    @Test void smallAndMonochromePlacementsPaintWithoutLosingTheFourGroups() {
        var panel = new NotesPanel();
        for (int width : new int[] {0, 1, 12, 30}) for (int height : new int[] {0, 1, 4, 8}) {
            Rect bounds = new Rect(0, 0, width, height);
            var placed = panel.place(bounds, true, true);
            placed.paint(new Canvas(new CellBuffer(Math.max(1, height), Math.max(1, width))), role -> CellStyle.DEFAULT, WidgetState.FOCUSED);
            assertEquals(4, panel.rows().size());
        }
    }

    @Test void filesystemFallbackIsLabelledAndNeverBecomesTheModifiedMetadataField() {
        var panel = new NotesPanel();
        var fallback = new NotesPanel.Note(Path.of("/notes/fallback.md"), "Fallback", List.of(), false, false, false,
            null, null, Instant.parse("2030-01-01T00:00:00Z"), "");
        panel.update(List.of(note("dated", List.of(), false, false), fallback), true, "");
        assertEquals(fallback.path(), panel.rows().get(1).value().note().path(), "Modified sort may use the file timestamp");
        panel.command(NotesPanel.Command.TOGGLE_DATES);
        assertTrue(panel.rows().get(1).trailingText().startsWith("File date:"));
        click(panel, "group:ALL:note:" + fallback.path(), PointerEvent.Button.LEFT);
        assertTrue(panel.status().startsWith("File date:"));
        assertNull(panel.selectedNote().modified());
    }

    private static NotesPanel.Note note(String id, List<String> tags, boolean favorite, boolean deleted) {
        return new NotesPanel.Note(Path.of("/notes/" + id + ".md"), id, tags, favorite, deleted, false,
            Instant.parse("2020-01-01T00:00:00Z"), Instant.parse("2020-01-01T00:00:00Z"), "");
    }
    private static List<String> roots(NotesPanel panel) { return panel.rows().stream().filter(row -> row.depth() == 0).map(row -> row.label()).toList(); }
    private static NotesPanel.Action click(NotesPanel panel, String key, PointerEvent.Button button) {
        int row = -1;
        for (int i = 0; i < panel.rows().size(); i++) if (panel.rows().get(i).value().key().equals(key)) { row = i; break; }
        assertTrue(row >= 0, "Missing row " + key);
        var placement = panel.place(BOUNDS, true, true);
        int physicalRow = row - placement.tree().state().firstVisibleIndex();
        return placement.handle(new PointerEvent(physicalRow, 12, PointerEvent.Kind.PRESS, button, Set.of()), FOCUS)
            .output().orElse(new NotesPanel.Action(NotesPanel.Kind.NONE, null, panel.scope()));
    }
    private static NotesPanel.Action key(NotesPanel panel, KeyStroke.Key key) {
        return panel.place(BOUNDS, true, true).handle(KeyStroke.of(key), FOCUS)
            .output().orElse(new NotesPanel.Action(NotesPanel.Kind.NONE, null, panel.scope()));
    }
}
