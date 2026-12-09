package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import dev.tuink.core.EditorClipboard;
import dev.tuink.core.EditorEngine;
import dev.tuink.core.EditorState;
import dev.tuink.core.LineText;
import dev.tuink.core.Position;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TabSession;
import dev.tuink.core.TextModel;
import dev.tuink.core.TabSearch;
import dev.tuink.render.TerminalEditorTextLayout;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SearchPresentationTest {
    @Test
    void aCompletedProviderCountGuidesRareNavigationWithoutRepeatingItsFileWideReads() throws Exception {
        Thread owner = Thread.currentThread();
        var reads = new AtomicInteger();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 4096; }
            @Override public ImmutableText lineText(int line) {
                assertFalse(Thread.currentThread() == owner, "Search text must remain on the worker");
                reads.incrementAndGet();
                return ImmutableText.of(line == 4095 ? "needle" : "noise");
            }
        };
        TabSession tab = tab("initial");
        tab.model().replaceLineSource(source, dev.tuink.editor.storage.DocumentFileMetadata.newDocument(source.lineCount()));
        var tabs = List.of(tab);
        var jobs = new ArrayDeque<Runnable>();
        var ui = SearchController.SearchUiOptions.DEFAULT;
        SearchOptions options = SearchController.toSearchOptions(ui);
        try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> new DocumentIoController(jobs::add))) {
            presentation.resolve(true, "needle", ui, tabs, 0);
            assertEquals(null, presentation.navigationIndex("needle", options, false, tabs, 0));
            Thread count = new Thread(jobs.removeFirst());
            count.start(); count.join(5000);
            assertFalse(count.isAlive());
            assertEquals(1, presentation.resolve(true, "needle", ui, tabs, 0).matchCount());
            assertEquals(4096, reads.get());
            var indexed = presentation.navigationIndex("needle", options, false, tabs, 0);
            assertTrue(indexed != null);
            assertEquals(1, indexed.retainedLines());
            var document = DocumentSnapshot.fromSource(new DocumentId("real-editor-id"), tab.model().revision(),
                tab.model().captureLineSource());
            var view = new ViewSnapshot(document.documentId(), new ViewId(1), document.revision(), 0,
                new TextPosition(0, 0), null);
            var found = new AtomicReference<TabSearch.ViewMatch>();
            Thread navigation = new Thread(() -> found.set(new TabSearch.Navigator().findAcrossSnapshots(
                List.of(document), 0, view, "needle", options, true, indexed,
                new StorageOperation(StorageOperation.Phase.STAGING), dev.tuink.core.SearchOperationContext.unlimited())));
            navigation.start(); navigation.join(5000);
            assertFalse(navigation.isAlive());
            assertTrue(found.get() != null);
            assertEquals(new TextPosition(4095, 0), found.get().anchor());
            assertTrue(reads.get() <= 4097, "Count hints must avoid a second whole-document scan");
            assertEquals(null, presentation.navigationIndex("other", options, false, tabs, 0));
            assertEquals(null, presentation.navigationIndex("needle", options, true, tabs, 0));
            assertEquals(null, presentation.navigationIndex("needle", SearchOptions.DEFAULT, false, tabs, 0));
            presentation.resolve(false, "needle", ui, tabs, 0);
            assertEquals(null, presentation.navigationIndex("needle", options, false, tabs, 0));
        }
    }

    @Test
    void countNavigationHintsIgnoreUnrelatedEditsButRejectAnEditedCountedDocument() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        TabSession active = providerTab(1_048_576, true, new AtomicInteger(), Thread.currentThread());
        TabSession other = tab("other");
        var tabs = List.of(active, other);
        var ui = SearchController.SearchUiOptions.DEFAULT;
        var options = SearchController.toSearchOptions(ui);
        try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> new DocumentIoController(jobs::add))) {
            presentation.resolve(true, "missing", ui, tabs, 0);
            Thread worker = new Thread(jobs.removeFirst());
            worker.start(); worker.join(5000);
            assertFalse(worker.isAlive());
            assertEquals(0, presentation.resolve(true, "missing", ui, tabs, 0).matchCount());
            var indexed = presentation.navigationIndex("missing", options, false, tabs, 0);
            assertTrue(indexed != null);
            other.model().replaceLines(List.of("changed elsewhere"));
            assertSame(indexed, presentation.navigationIndex("missing", options, false, tabs, 0));
            active.model().replaceLines(List.of("missing"));
            assertEquals(null, presentation.navigationIndex("missing", options, false, tabs, 0));
        }
    }

    @Test
    void residentLargeCountsDebounceToTheLatestQueryAndPublishOnlyOnTheOwner() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        AtomicLong now = new AtomicLong();
        TabSession tab = tab("a".repeat(2_097_154));
        try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> new DocumentIoController(jobs::add), now::get, 150)) {
            assertEquals(-1, presentation.resolve(true, "a", SearchController.SearchUiOptions.DEFAULT,
                List.of(tab), 0).matchCount());
            assertEquals(150, presentation.nanosUntilWakeup(0));
            now.set(100);
            presentation.resolve(true, "aa", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
            assertTrue(jobs.isEmpty(), "Replaced queries must not queue a whole-document scan");
            now.set(249);
            presentation.collect();
            assertTrue(jobs.isEmpty());
            now.set(250);
            presentation.collect();
            assertEquals(1, jobs.size());
            Thread worker = new Thread(jobs.removeFirst());
            worker.start(); worker.join(5000);
            assertFalse(worker.isAlive());
            var completed = presentation.resolve(true, "aa", SearchController.SearchUiOptions.DEFAULT,
                List.of(tab), 0);
            assertEquals(1_048_577L, completed.matchCount());
            assertEquals("Find 1048577", completed.summary());
            assertEquals(-1, presentation.nanosUntilWakeup(250));
        }
    }

    @Test
    void knownScopesUpToTwoMiUtf16StartOnTheWorkerWithoutTheLargeFileDelay() throws Exception {
        Thread owner = Thread.currentThread();
        for (int units : new int[] {1_048_576, 2_097_152}) {
            var jobs = new ArrayDeque<Runnable>();
            var reads = new AtomicInteger();
            TabSession tab = providerTab(units, true, reads, owner);
            try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                    () -> new DocumentIoController(jobs::add), () -> 0L, 150_000_000L)) {
                var pending = presentation.resolve(true, "a", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
                assertEquals(-1, pending.matchCount());
                assertEquals(1, jobs.size(), "A cheap known scope must start before its debounce deadline");
                assertEquals(0, reads.get(), "Immediate scheduling must retain worker-only text access");
                Thread worker = new Thread(jobs.removeFirst());
                worker.start(); worker.join(5000);
                assertFalse(worker.isAlive());
                var completed = presentation.resolve(true, "a", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
                assertEquals(units, completed.matchCount());
                assertEquals(1, reads.get());
                assertEquals(-1, presentation.nanosUntilWakeup(0));
            }
        }
    }

    @Test
    void unknownAndLargeAggregateScopesKeepTheConfiguredDebounceWithoutReadingTheirProviders() {
        Thread owner = Thread.currentThread();
        var reads = new AtomicInteger();
        List<List<TabSession>> scopes = List.of(
            List.of(providerTab(1_048_576, false, reads, owner)),
            List.of(providerTab(1_048_577, true, reads, owner), providerTab(1_048_577, true, reads, owner)));
        var allTabs = new SearchController.SearchUiOptions(true, SearchOptions.MatchMode.SUBSTRING, true);
        for (var tabs : scopes) {
            var jobs = new ArrayDeque<Runnable>();
            var now = new AtomicLong();
            try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                    () -> new DocumentIoController(jobs::add), now::get, 150)) {
                presentation.resolve(true, "a", allTabs, tabs, 0);
                assertEquals(150, presentation.nanosUntilWakeup(0));
                now.set(149); presentation.collect();
                assertTrue(jobs.isEmpty());
                now.set(150); presentation.collect();
                assertEquals(1, jobs.size());
                assertEquals(0, reads.get());
            }
        }
    }

    @Test
    void aLocalQueryDoesNotReadOrCaptureAnUnrelatedLargeDiskDocument() {
        AtomicInteger reads = new AtomicInteger();
        TabSession inactive = tab("initial");
        inactive.model().replaceLineSource(new ImmutableLineSource() {
            @Override public int lineCount() { return 100_000; }
            @Override public ImmutableText lineText(int line) {
                reads.incrementAndGet();
                throw new AssertionError("A local query must not scan an unrelated disk document");
            }
        }, dev.tuink.editor.storage.DocumentFileMetadata.newDocument(100_000));
        TabSession active = tab("needle");
        var jobs = new ArrayDeque<Runnable>();
        try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> new DocumentIoController(jobs::add))) {
            var result = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT,
                List.of(active, inactive), 0);
            assertEquals(1, result.matchCount());
            assertArrayEquals(new boolean[] {true, false}, result.tabMatchFlags());
            assertEquals(0, reads.get());
            assertTrue(jobs.isEmpty());
        }
    }

    @Test
    void logMarkerChangesReuseTheOtherMarkersAndNeverReadTheDormantEditorOrProvider() {
        var plain = new CountingModel("needle");
        var dormant = new CountingModel("needle");
        var tabs = List.of(tab("other"), tab(plain), tab(dormant));
        var ui = SearchController.SearchUiOptions.DEFAULT;
        var disk = new ImmutableLineSource() {
            public int lineCount() { return 1; }
            public ImmutableText lineText(int line) { throw new AssertionError("Markers must not load disk pages"); }
        };
        try (var view = new OpeningPreviewView(); var search = new SearchPresentation()) {
            view.adoptReady(new DocumentReadyRange(disk, 4, 4, "UTF-8", 1, 1, true));
            java.util.function.IntFunction<TabContent> logAt = index -> index == 2 ? view.content() : null;
            dormant.lineReads = 0;
            var before = search.resolve(true, "needle", ui, tabs, 0, null, logAt);
            assertArrayEquals(new boolean[] {false, true, false}, before.tabMatchFlags());
            int plainReads = plain.lineReads;
            view.adoptLive(new LogFrame(1, 2, 0, 10, 10, List.of("textneedle"),
                false, true, false, LogFrame.Change.APPEND, List.of(0L), "UTF-8"));
            var after = search.resolve(true, "needle", ui, tabs, 0, null, logAt);
            assertArrayEquals(new boolean[] {false, true, true}, after.tabMatchFlags());
            assertArrayEquals(new boolean[] {false, true, false}, before.tabMatchFlags());
            assertSame(after.tabMatchFlags(), search.resolve(true, "needle", ui, tabs, 0, null, logAt).tabMatchFlags());
            view.adoptLive(new LogFrame(2, 1, 900, 906, 906, List.of("needle"),
                true, true, false, LogFrame.Change.ROTATED, List.of(900L), "UTF-8"));
            var clipped = search.resolve(true, "needle", ui, tabs, 0, null, logAt);
            assertArrayEquals(new boolean[] {false, true, false}, clipped.tabMatchFlags());
            assertEquals(plainReads, plain.lineReads);
            assertEquals(0, dormant.lineReads);
            assertArrayEquals(new boolean[] {false, true, true},
                search.resolve(true, "needle", ui, tabs, 0).tabMatchFlags(), "leaving Log restores the editor marker");
        }
    }

    @Test
    void aDetachedLocalCountKeepsResidentMarkersFreshWithoutReadingAnotherProviderOrRecounting() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        var activeReads = new AtomicInteger();
        var inactiveReads = new AtomicInteger();
        var active = providerTab(15, false, activeReads, Thread.currentThread());
        var inactive = providerTab(15, true, inactiveReads, Thread.currentThread());
        var dormant = new CountingModel("a");
        var tabs = List.of(active, inactive, tab(dormant), tab("a"));
        var ui = SearchController.SearchUiOptions.DEFAULT;
        try (var view = new OpeningPreviewView(); var search = new SearchPresentation(
                SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, () -> new DocumentIoController(jobs::add))) {
            view.adoptLive(new LogFrame(1, 1, 0, 1, 1, List.of("a"), false, true, false, LogFrame.Change.INITIAL));
            java.util.function.IntFunction<TabContent> logAt = index -> index == 2 ? view.content() : null;
            dormant.lineReads = 0;
            search.resolve(true, "a", ui, tabs, 0, null, logAt);
            Thread worker = new Thread(jobs.remove());
            worker.start(); worker.join(5000);
            assertFalse(worker.isAlive());

            var before = search.resolve(true, "a", ui, tabs, 0, null, logAt);
            assertEquals(15, before.matchCount());
            assertArrayEquals(new boolean[] {true, false, true, true}, before.tabMatchFlags());
            assertSame(before, search.resolve(true, "a", ui, tabs, 0, null, logAt));
            view.adoptLive(new LogFrame(2, 1, 0, 1, 1, List.of("b"), false, true, false, LogFrame.Change.ROTATED));
            var after = search.resolve(true, "a", ui, tabs, 0, null, logAt);
            assertArrayEquals(new boolean[] {true, false, false, true}, after.tabMatchFlags());
            assertEquals(15, after.matchCount());
            assertTrue(before.tabMatchFlags()[2]);
            assertEquals(0, dormant.lineReads);
            assertEquals(0, inactiveReads.get());
            assertEquals(1, activeReads.get());
            assertTrue(jobs.isEmpty());
        }
    }

    @Test
    void pagedCountScansOnceOnWorkerEvenWhenEveryLineEvictsThePreviousPage() throws Exception {
        Thread owner = Thread.currentThread();
        var jobs = new ArrayDeque<Runnable>();
        AtomicInteger workerReads = new AtomicInteger();
        AtomicInteger resident = new AtomicInteger(-1);
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 100; }
            @Override public ImmutableText lineText(int line) {
                if (resident.get() != line) throw new TextReadPendingException(operation -> {
                    assertFalse(Thread.currentThread() == owner, "Owner must never load a page");
                    operation.checkCancelled();
                    workerReads.incrementAndGet(); resident.set(line);
                });
                return ImmutableText.of("needle " + line);
            }
        };
        TabSession tab = tab("initial");
        tab.model().replaceLineSource(source, dev.tuink.editor.storage.DocumentFileMetadata.newDocument(source.lineCount()));
        try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> new DocumentIoController(jobs::add))) {
            var pending = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
            assertEquals(-1, pending.matchCount());
            assertTrue(pending.summary().startsWith("Searching"));
            assertEquals(0, workerReads.get());
            Thread worker = new Thread(jobs.remove());
            worker.start(); worker.join(5000);
            assertFalse(worker.isAlive());
            var complete = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
            assertEquals(100, complete.matchCount());
            assertArrayEquals(new boolean[] {true}, complete.tabMatchFlags());
            assertEquals(100, workerReads.get(), "Bounded page cache must not restart the file-wide scan");
            assertSame(complete, presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0));
            assertEquals(100, workerReads.get());
        }
    }

    @Test
    void replacingSearchInputRevokesAQueuedScanBeforeItReadsTheOldDocument() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        AtomicInteger reads = new AtomicInteger();
        TabSession tab = tab("initial");
        tab.model().replaceLineSource(new ImmutableLineSource() {
            @Override public int lineCount() { return 1; }
            @Override public ImmutableText lineText(int line) {
                throw new TextReadPendingException(operation -> { reads.incrementAndGet(); operation.checkCancelled(); });
            }
        }, tab.model().fileMetadata());
        try (var presentation = new SearchPresentation(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> new DocumentIoController(jobs::add))) {
            presentation.resolve(true, "old", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
            var hidden = presentation.resolve(false, "old", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
            assertFalse(presentation.busy());
            assertEquals("", hidden.summary());
            Thread worker = new Thread(jobs.remove());
            worker.start(); worker.join(5000);
            assertEquals(0, reads.get());
        }
    }

    @Test
    void expensiveSearchIsExplicitlyIncompleteAndItsFailureIsCachedUntilInputsChange() {
        TabSession tab = tab("a".repeat(132));
        SearchPresentation presentation = new SearchPresentation(0);
        var options = new SearchController.SearchUiOptions(true, SearchOptions.MatchMode.WILDCARD, false);
        String query = "a".repeat(64) + "?a";

        var rejected = presentation.resolve(true, query, options, List.of(tab), 0);

        assertEquals(-1, rejected.matchCount());
        assertEquals("", rejected.query());
        assertTrue(rejected.error().startsWith("Search is too complex"));
        assertEquals("Search is too complex", rejected.summary());
        assertTrue(rejected.error().contains("use strict search"));
        assertSame(rejected, presentation.resolve(true, query, options, List.of(tab), 0));
        var simpler = presentation.resolve(true, "a?a", options, List.of(tab), 0);
        assertEquals(44, simpler.matchCount());
        assertEquals("", simpler.error());
        assertFalse(simpler.query().isEmpty());

        presentation.resolve(true, query, options, List.of(tab), 0);
        tab.model().replaceLines(List.of("short"));
        var edited = presentation.resolve(true, query, options, List.of(tab), 0);
        assertEquals(0, edited.matchCount());
        assertEquals("", edited.error());
    }

    @Test
    void countsAndOptionalTabMarkersHaveIndependentBudgets() {
        TabSession tab = tab("a".repeat(66));
        SearchPresentation presentation = new SearchPresentation(100);
        var options = new SearchController.SearchUiOptions(true, SearchOptions.MatchMode.WILDCARD, false);

        String query = "a".repeat(64) + "?a";
        var complete = presentation.resolve(true, query, options, List.of(tab), 0);

        assertEquals(1, complete.matchCount());
        assertEquals(query, complete.query());
        assertEquals("", complete.error());
        assertArrayEquals(new boolean[] {true}, complete.tabMatchFlags());
    }

    @Test
    void inactiveMarkerFailureKeepsTheActiveSearchAndIsCachedAcrossCursorOnlyFrames() {
        CountingModel costlyModel = new CountingModel("a".repeat(1000) + "z");
        TabSession costly = tab(costlyModel);
        TabSession active = tab("a".repeat(160) + "z");
        List<TabSession> tabs = List.of(costly, active);
        SearchPresentation presentation = new SearchPresentation(400);
        var local = new SearchController.SearchUiOptions(true, SearchOptions.MatchMode.WILDCARD, false);
        String query = "a?".repeat(80) + "z";
        costlyModel.lineReads = 0;

        var complete = presentation.resolve(true, query, local, tabs, 1);

        assertEquals(1, complete.matchCount());
        assertEquals("Find 1", complete.summary());
        assertEquals(query, complete.query());
        assertEquals("", complete.error());
        assertArrayEquals(new boolean[] {false, true}, complete.tabMatchFlags());
        int markerReads = costlyModel.lineReads;
        assertTrue(markerReads > 0, "The inactive marker must actually reach its work limit");
        for (int frame = 0; frame < 10; frame++) {
            active.engine().moveCursorTo(new Position(0, frame));
            var cursorOnly = presentation.resolve(true, query, local, tabs, 1);
            assertSame(complete.tabMatchFlags(), cursorOnly.tabMatchFlags());
            assertEquals(1, cursorOnly.matchCount());
            assertEquals("", cursorOnly.error());
        }
        assertEquals(markerReads, costlyModel.lineReads, "A failed marker scan must be cached");

        var global = new SearchController.SearchUiOptions(true, SearchOptions.MatchMode.WILDCARD, true);
        var rejected = presentation.resolve(true, query, global, tabs, 1);
        assertEquals(-1, rejected.matchCount());
        assertEquals("", rejected.query());
        assertTrue(rejected.error().startsWith("Search is too complex"));
        int globalReads = costlyModel.lineReads;
        assertSame(rejected, presentation.resolve(true, query, global, tabs, 1));
        assertEquals(globalReads, costlyModel.lineReads, "The global count failure must also be cached");

        var localAgain = presentation.resolve(true, query, local, tabs, 1);
        assertEquals(query, localAgain.query());
        assertEquals(1, localAgain.matchCount());
        assertEquals("", localAgain.error());
        assertEquals(globalReads, costlyModel.lineReads, "Changing scope must not retry unchanged failed markers");

        costlyModel.replaceLines(List.of("a"));
        int beforeEditRefresh = costlyModel.lineReads;
        var edited = presentation.resolve(true, query, local, tabs, 1);
        assertArrayEquals(new boolean[] {false, true}, edited.tabMatchFlags());
        assertTrue(costlyModel.lineReads > beforeEditRefresh, "Editing a tab must invalidate its failed marker scan");

        var simpler = presentation.resolve(true, "a", local, tabs, 1);
        assertEquals(160, simpler.matchCount());
        assertArrayEquals(new boolean[] {true, true}, simpler.tabMatchFlags());
    }

    @Test
    void failedActiveOnlyCountDoesNotRescanWhenInactiveTabsChange() {
        CountingModel costlyModel = new CountingModel("a".repeat(1000) + "z");
        TabSession active = tab(costlyModel);
        TabSession inactive = tab("other");
        SearchPresentation presentation = new SearchPresentation(0);
        var options = new SearchController.SearchUiOptions(true, SearchOptions.MatchMode.WILDCARD, false);
        String query = "a?".repeat(80) + "z";
        var rejected = presentation.resolve(true, query, options, List.of(active, inactive), 0);
        int countReads = costlyModel.lineReads;

        inactive.model().replaceLines(List.of("edited elsewhere"));

        assertSame(rejected, presentation.resolve(true, query, options, List.of(active, inactive), 0));
        assertEquals(countReads, costlyModel.lineReads);
        var addedTab = presentation.resolve(true, query, options, List.of(active, inactive, tab("new")), 0);
        assertEquals(-1, addedTab.matchCount());
        assertArrayEquals(new boolean[] {false, false, false}, addedTab.tabMatchFlags());
        assertEquals(countReads, costlyModel.lineReads);
    }

    @Test
    void countsFollowTheSelectedScopeWhileMarkersDescribeAllMatchingTabs() {
        TabSession first = tab("\t \t");
        TabSession second = tab("\t");
        TabSession other = tab("other");
        List<TabSession> tabs = List.of(first, second, other);
        SearchPresentation presentation = new SearchPresentation();

        SearchPresentation.Snapshot single = presentation.resolve(true, "\t", SearchController.SearchUiOptions.DEFAULT, tabs, 0);

        assertEquals(2, single.matchCount());
        assertEquals("Find 2", single.summary());
        assertArrayEquals(new boolean[] {true, true, false}, single.tabMatchFlags());
        var allOptions = new SearchController.SearchUiOptions(false, SearchOptions.MatchMode.SUBSTRING, true);
        SearchPresentation.Snapshot all = presentation.resolve(true, "\t", allOptions, tabs, 0);
        assertEquals(3, all.matchCount());
        assertEquals("Find 3 in 3 tabs", all.summary());
        SearchPresentation.Snapshot switched = presentation.resolve(true, "\t", SearchController.SearchUiOptions.DEFAULT, tabs, 1);
        assertEquals(1, switched.matchCount());
        assertEquals("Find 1", switched.summary());
    }

    @Test
    void cursorOnlyFramesReuseMarkersAndEditsInvalidateTheDerivedValues() {
        TabSession tab = tab("needle");
        SearchPresentation presentation = new SearchPresentation();
        var before = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
        tab.engine().moveCursorTo(new Position(0, 3));
        var cursorOnly = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
        assertSame(before.tabMatchFlags(), cursorOnly.tabMatchFlags());
        assertEquals(1, cursorOnly.matchCount());

        tab.engine().selectAll();
        tab.engine().insertInput("changed");
        var changed = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
        assertEquals(0, changed.matchCount());
        assertArrayEquals(new boolean[] {false}, changed.tabMatchFlags());
        var hidden = presentation.resolve(false, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(tab), 0);
        assertEquals("", hidden.query());
        assertEquals("", hidden.summary());
        assertArrayEquals(new boolean[] {false}, hidden.tabMatchFlags());
    }

    @Test
    void replacingATabWithAnotherModelAtTheSameRevisionRecomputesItsMarker() {
        TabSession matching = tab("needle");
        TabSession replacement = tab("other");
        assertEquals(matching.model().revision(), replacement.model().revision());
        SearchPresentation presentation = new SearchPresentation();
        var before = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(matching), 0);
        assertArrayEquals(new boolean[] {true}, before.tabMatchFlags());

        var after = presentation.resolve(true, "needle", SearchController.SearchUiOptions.DEFAULT, List.of(replacement), 0);

        assertEquals(0, after.matchCount());
        assertArrayEquals(new boolean[] {false}, after.tabMatchFlags());
    }

    private static TabSession tab(String text) {
        TabSession session = TabSession.createEmpty(TerminalEditorTextLayout::new, new EditorClipboard());
        session.engine().insertInput(text);
        return session;
    }

    private static TabSession providerTab(int units, boolean knownLength, AtomicInteger reads, Thread owner) {
        ImmutableText line = ImmutableText.of("a".repeat(units));
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 1; }
            @Override public long utf16Length() { return knownLength ? units : -1; }
            @Override public ImmutableText lineText(int index) {
                assertFalse(Thread.currentThread() == owner, "Count providers must remain worker-only");
                java.util.Objects.checkIndex(index, 1);
                reads.incrementAndGet();
                return line;
            }
        };
        TabSession tab = tab("initial");
        tab.model().replaceLineSource(source, tab.model().fileMetadata());
        return tab;
    }

    private static TabSession tab(TextModel model) {
        EditorState state = new EditorState();
        var layout = new TerminalEditorTextLayout(model);
        return new TabSession(model, state, layout, new EditorEngine(model, state, layout));
    }

    private static final class CountingModel extends TextModel {
        private int lineReads;

        private CountingModel(String text) {
            super(new SimpleLineBuffer());
            replaceLines(List.of(text));
        }

        @Override
        public LineText lineText(int line) {
            lineReads++;
            return super.lineText(line);
        }
    }
}
