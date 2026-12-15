package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

class DetachedTabSearchNavigatorTest {
    @Test void nextAfterALookaheadReplacementAdvancesWithoutChangingTheLiveSelection() {
        var tab = TabSession.createEmpty(LogicalEditorTextLayout::new, new EditorClipboard());
        tab.engine().insertInput("a-\nb-");
        tab.engine().moveCursorTo(new Position(0, 0));
        var backend = CoreDocumentBackend.adopt(new DocumentId("search"), tab);
        var regex = new SearchOptions(false, SearchOptions.MatchMode.REGEX);
        assertTrue(tab.engine().replaceCurrentOrNext("(?=-)", "!", regex));
        var view = backend.view(backend.defaultViewId());
        var origin = backend.searchView(backend.defaultViewId(), "(?=-)", regex, true);
        assertEquals(view, backend.searchView(backend.defaultViewId(), "(?=-)", regex, false));
        assertEquals(view, backend.searchView(backend.defaultViewId(), "$", regex, true));
        assertEquals(view, backend.searchView(backend.defaultViewId(), "(?=-)", SearchOptions.DEFAULT, true));
        var found = new TabSearch.Navigator().findAcrossSnapshots(List.of(backend.snapshot()), 0, origin,
            "(?=-)", regex, true, StorageOperation.untracked(), SearchOperationContext.unlimited());
        assertEquals(new TextPosition(1, 1), found.cursor());
        assertEquals(view, backend.view(backend.defaultViewId()));
        assertEquals(new TextPosition(0, 1), view.selectionAnchor());
        tab.engine().moveCursorTo(tab.state().getCursor());
        assertEquals(backend.view(backend.defaultViewId()),
            backend.searchView(backend.defaultViewId(), "(?=-)", regex, true));
    }

    @Test void repeatedDetachedNextPreservesCanonicalLineProgressAcrossSnapshotWrappers() {
        var source = ImmutableLineSources.fromStrings(List.of("x".repeat(100_000) + "a ".repeat(1000)));
        var id = new DocumentId("detached-cache");
        var navigator = new TabSearch.Navigator();
        TextPosition cursor = new TextPosition(0, 100_000), anchor = null;
        for (int next = 0; next < 100; next++) {
            var snapshot = DocumentSnapshot.fromSource(id, 0, source);
            var view = new ViewSnapshot(id, new ViewId(1), 0, next, cursor, anchor);
            var found = navigator.findAcrossSnapshots(List.of(snapshot), 0, view, "a", SearchOptions.DEFAULT, true,
                new StorageOperation(StorageOperation.Phase.STAGING), SearchOperationContext.unlimited());
            assertNotNull(found);
            assertEquals(100_000 + 2 * next, found.anchor().utf16Offset());
            cursor = found.cursor(); anchor = found.anchor();
        }
        assertTrue(navigator.scanSteps() < 101_000,
            "Recreating a detached engine/view must not rescan the large prefix on every Next");
        assertTrue(navigator.retainedResults() <= SearchNavigation.RESULT_CAPACITY);
        assertTrue(navigator.retainedCheckpoints() <= SearchNavigation.CHECKPOINT_CAPACITY);
        navigator.clear();
        assertEquals(0, navigator.retainedResults());
    }

    @Test void aNewSourceRevisionCannotReuseThePreviousLinesResults() {
        var id = new DocumentId("changing");
        var navigator = new TabSearch.Navigator();
        var first = new DocumentSnapshot(id, 0, List.of("a x"));
        var second = new DocumentSnapshot(id, 1, List.of("x a"));
        for (var document : List.of(first, second)) {
            var view = new ViewSnapshot(id, new ViewId(1), document.revision(), 0, new TextPosition(0, 0), null);
            var found = navigator.findAcrossSnapshots(List.of(document), 0, view, "a", SearchOptions.DEFAULT, true,
                new StorageOperation(StorageOperation.Phase.STAGING), SearchOperationContext.unlimited());
            assertEquals(document == first ? 0 : 2, found.anchor().utf16Offset());
        }
    }

    @Test void crossTabOrderAndWrappingAgreeWithTheExistingDetachedTraversal() {
        var first = new DocumentSnapshot(new DocumentId("first"), 0, List.of("needle tail"));
        var second = new DocumentSnapshot(new DocumentId("second"), 0, List.of("other needle"));
        var docs = List.of(first, second);
        var navigator = new TabSearch.Navigator();
        for (boolean next : List.of(false, true)) {
            var view = new ViewSnapshot(first.documentId(), new ViewId(1), 0, 0,
                new TextPosition(0, 6), new TextPosition(0, 0));
            var operation = new StorageOperation(StorageOperation.Phase.STAGING);
            var expected = TabSearch.findAcrossViews(docs.stream().map(doc -> doc.forRead(operation)).toList(),
                0, view, "needle", SearchOptions.DEFAULT, next, SearchOperationContext.unlimited());
            assertEquals(expected, navigator.findAcrossSnapshots(docs, 0, view, "needle", SearchOptions.DEFAULT,
                next, operation, SearchOperationContext.unlimited()));
        }
    }
}
