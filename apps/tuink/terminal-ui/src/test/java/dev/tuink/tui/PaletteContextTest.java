package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaletteContextTest {
    @Test void gitAndNotesAreIndependentCapabilitiesAndAppearTogether() {
        var model = new PaletteModel();
        assertTrue(ids(model).isEmpty());
        model.files(true);
        assertEquals(List.of(PaletteModel.Id.FILES, PaletteModel.Id.FILE_SEARCH), ids(model));
        model.git(true); model.history(true);
        assertTrue(ids(model).containsAll(List.of(PaletteModel.Id.GIT, PaletteModel.Id.GIT_BRANCHES, PaletteModel.Id.HISTORY)));
        model.notes(true);
        assertEquals(PaletteModel.Id.values().length, model.active().size());
        assertEquals(model.active().size(), model.active().stream().map(value -> value.id.slot).distinct().count());
        model.git(false);
        assertTrue(ids(model).contains(PaletteModel.Id.HISTORY), "File History does not depend on the workspace repository");
        model.history(false);
        assertEquals(List.of(PaletteModel.Id.FILES, PaletteModel.Id.FILE_SEARCH, PaletteModel.Id.NOTES, PaletteModel.Id.NOTE_SEARCH), ids(model));
        model.notes(false); assertEquals(2, model.active().size());
    }
    @Test void availabilityChangesKeepEachPalettesExpansionHeightAndRelativeOrder() {
        var model = new PaletteModel(); model.git(true); model.notes(true);
        var changes = model.palette(PaletteModel.Id.GIT); var branches = model.palette(PaletteModel.Id.GIT_BRANCHES);
        changes.height = 9; changes.expanded = false; branches.height = 17;
        model.move(SidebarState.Content.GIT_BRANCHES, -1);
        assertTrue(ids(model).indexOf(PaletteModel.Id.GIT_BRANCHES) < ids(model).indexOf(PaletteModel.Id.GIT));
        model.git(false); model.git(true);
        assertEquals(9, changes.height); assertFalse(changes.expanded); assertEquals(17, branches.height);
        assertTrue(ids(model).contains(PaletteModel.Id.NOTES));
    }
    private static List<PaletteModel.Id> ids(PaletteModel model) { return model.active().stream().map(value -> value.id).toList(); }
}
