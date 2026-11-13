package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.search.SearchOptions;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TabSearchWorkerTest {
    @Test
    void detachedTraversalMatchesExistingTabOrderAndSelectionSemanticsInBothDirections() {
        var options = List.of(SearchOptions.DEFAULT,
            new SearchOptions(false, SearchOptions.MatchMode.REGEX));
        for (SearchOptions option : options) for (String query : List.of("needle", "aa", "(?=a)")) {
            for (boolean next : List.of(false, true)) for (int origin : List.of(0, 2, 6, 10)) {
                var tabs = List.of(tab("aa needle aa\nneedle"), tab("other aa needle"), tab("aa\nneedle aa"));
                var active = tabs.get(0);
                active.engine().moveCursorTo(new Position(0, origin));
                compare(tabs, query, option, next);
                active.engine().restoreSelection(new Position(0, 9), new Position(0, 3));
                compare(tabs, query, option, next);
            }
        }
    }

    private static void compare(List<TabSession> tabs, String query, SearchOptions options, boolean next) {
        var snapshots = new ArrayList<DocumentSnapshot>();
        for (int index = 0; index < tabs.size(); index++) {
            TextModel model = tabs.get(index).model();
            snapshots.add(DocumentSnapshot.fromSource(new DocumentId("tab-" + index), model.revision(), model.captureLineSource()));
        }
        EditorState state = tabs.get(0).state();
        var view = new ViewSnapshot(snapshots.get(0).documentId(), new ViewId(1), snapshots.get(0).revision(), 0,
            position(state.getCursor()), position(state.getSelectionAnchor()));
        var found = TabSearch.findAcrossViews(snapshots, 0, view, query, options, next, SearchOperationContext.unlimited());
        int expected = next ? TabSearch.findNextAcrossTabs(tabs, 0, query, options)
            : TabSearch.findPreviousAcrossTabs(tabs, 0, query, options);
        if (expected < 0) assertNull(found);
        else {
            assertNotNull(found);
            assertEquals(expected, found.tabIndex());
            assertEquals(position(tabs.get(expected).state().getCursor()), found.cursor());
            assertEquals(position(tabs.get(expected).state().getSelectionAnchor()), found.anchor());
        }
    }

    private static TextPosition position(Position value) {
        return value == null ? null : new TextPosition(value.line(), value.col());
    }

    private static TabSession tab(String text) {
        TabSession tab = TabSession.createEmpty(LogicalEditorTextLayout::new, new EditorClipboard());
        tab.engine().insertInput(text);
        return tab;
    }
}
