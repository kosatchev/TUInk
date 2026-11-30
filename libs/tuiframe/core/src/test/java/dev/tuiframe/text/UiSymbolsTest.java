package dev.tuiframe.text;

import dev.tuiframe.cell.CellText;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UiSymbolsTest {
    @Test void profilesKeepControlsDistinctAndLeaveUserLabelsAlone() {
        assertEquals("▸▾▶▼", UiSymbols.tree(false) + UiSymbols.tree(true)
            + UiSymbols.control(false) + UiSymbols.control(true));
        try (var ignored = UiSymbols.use(() -> UiSymbols.ASCII)) {
            assertEquals("+->v", UiSymbols.tree(false) + UiSymbols.tree(true)
                + UiSymbols.control(false) + UiSymbols.control(true));
            assertEquals("+--+ | [x] (*)", UiSymbols.drawing("┌──┐ │ [✓] (●)"));
            assertEquals("A -> B...", UiSymbols.label("A → B…"));
            assertEquals("a→b", CellText.fit("a→b", 3));
            assertEquals(">", CellText.ellipsizeMiddle("filename", 1, 0));
            assertEquals("...name", CellText.ellipsizeMiddle("long-filename", 7, 4));
        }
        assertEquals(UiSymbols.UNICODE, UiSymbols.current());
    }
}
