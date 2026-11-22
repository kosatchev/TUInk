package dev.tuink.tui;

import dev.tuink.editor.diff.TextComparison;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.flow.DiffLayout;
import dev.tuiframe.surface.ReadOnlyTextSurface;
import dev.tuiframe.surface.TextSurfaceInteraction;
import dev.tuiframe.memory.RenderMemoryBudget;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GitDiffSelectionTest {
    private static final String CONTEXT = "\talpha + │ e\u0301界";
    private static RepositoryHistory.FileDiff diff() {
        var files = GitDiffFilesTest.files(1);
        var rows = List.of(
            new TextComparison.Row('h', -1, -1, -1, "--- Parent"),
            new TextComparison.Row('h', -1, -1, -1, "+++ Commit"),
            new TextComparison.Row('@', -1, -1, -1, "@@ -1,3 +1,4 @@"),
            new TextComparison.Row(' ', 0, 0, 0, CONTEXT),
            new TextComparison.Row('-', 1, -1, -1, "\told\\literal"),
            new TextComparison.Row('+', -1, 1, 1, "\tnew\\literal"),
            new TextComparison.Row(' ', 2, 2, 2, "tail"),
            new TextComparison.Row('@', -1, -1, -1, "@@ -3,0 +4,1 @@"),
            new TextComparison.Row('+', -1, 3, 3, ""));
        return new RepositoryHistory.FileDiff(new RepositoryHistory.FileRequest(files, files.changes().getFirst()),
            new TextComparison(rows, List.of(2, 7), false, ""));
    }
    private static DiffTab tab() { return new DiffTab(diff(), 1, ignored -> {}, ignored -> {}); }
    @Test void unifiedCopyUsesRawTextAndPreservesTabsAndSourceSymbols() {
        var tab = tab(); tab.prepare(new Rect(0, 0, 80, 20), true);
        tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
        assertEquals(CONTEXT + "\n\told\\literal\n\tnew\\literal\ntail\n", tab.copiedText());
        assertFalse(tab.copiedText().contains("@@")); assertFalse(tab.copiedText().contains("Parent"));
    }
    @Test void parallelCopyLocksToOneOriginalSideAndKeepsLiteralSeparators() {
        var tab = tab(); tab.diffLayout(DiffLayout.PARALLEL); tab.prepare(new Rect(0, 0, 81, 20), true);
        var view = tab.diffFiles(); view.selectBefore(false);
        tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
        assertEquals(CONTEXT + "\n\tnew\\literal\ntail\n", tab.copiedText());
        view.selectBefore(true);
        tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
        assertEquals(CONTEXT + "\n\told\\literal\ntail", tab.copiedText());
    }
    @Test void keyboardSelectionRespectsTabStopsAndWholeUnicodeGraphemes() {
        var tab = tab(); var bounds = new Rect(0, 0, 80, 20); var view = tab.diffFiles();
        int row = find(view, CONTEXT); tab.select(row);
        var placed = tab.prepare(bounds, true);
        var focus = new FocusContext(true, true, FocusSpace.root(bounds));
        placed.handle(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT, KeyStroke.Modifier.SHIFT), focus);
        assertEquals("\t", tab.copiedText());
        placed.handle(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.SHIFT), focus);
        assertEquals(CONTEXT, tab.copiedText());
        try (var surface = new ReadOnlyTextSurface(1, ignored -> "e\u0301界", RenderMemoryBudget.bounded(1 << 20))) {
            assertEquals(0, surface.positionAt(new TextSurfaceInteraction.Visual(0, 0)).offset());
            assertEquals(2, surface.positionAt(new TextSurfaceInteraction.Visual(0, 1)).offset());
            assertEquals(2, surface.positionAt(new TextSurfaceInteraction.Visual(0, 2)).offset());
            assertEquals(3, surface.positionAt(new TextSurfaceInteraction.Visual(0, 3)).offset());
        }
    }
    @Test void mouseDragCopiesTheExactSubstringWithoutPrefixesAndReleasesCapture() {
        var copied = new AtomicReference<String>();
        var tab = new DiffTab(diff(), 1, copied::set, ignored -> {});
        var bounds = new Rect(0, 0, 80, 20); var placed = tab.prepare(bounds, true);
        var focus = new FocusContext(true, true, FocusSpace.root(bounds));
        int row = find(tab.diffFiles(), CONTEXT), y = placed.list.contentBounds().y() + row - placed.list.state().firstVisibleIndex();
        var first = placed.handle(new PointerEvent(y, 14, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()), focus);
        assertEquals(PointerCaptureRequest.ACQUIRE, first.pointerCaptureRequest());
        placed.handle(new PointerEvent(y, 23, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT, Set.of()), focus);
        var last = placed.handle(new PointerEvent(y, 23, PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT, Set.of()), focus);
        assertEquals(PointerCaptureRequest.RELEASE, last.pointerCaptureRequest()); assertFalse(placed.pointerCaptureActive());
        tab.commands().copy().execute(PresentationCommands.CopyAction.COPY);
        assertEquals("\talpha", copied.get());
    }
    @Test void layoutChangesAndCollapsingTheFileRetireTheSelection() {
        var tab = tab(); var view = tab.diffFiles(); tab.prepare(new Rect(0, 0, 80, 20), true);
        tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
        assertTrue(tab.copiedText().contains("old"));
        tab.diffLayout(DiffLayout.PARALLEL);
        assertEquals("", tab.copiedText());
        tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
        view.collapse(view.firstFile());
        assertEquals("", tab.copiedText());
    }
    @Test void emptyParallelSideAndHeadersDoNotReplaceTheClipboardWithTheOtherSide() {
        var copied = new AtomicReference<>("keep");
        var tab = new DiffTab(diff(), 1, copied::set, ignored -> {});
        tab.diffLayout(DiffLayout.PARALLEL); tab.prepare(new Rect(0, 0, 81, 20), true);
        tab.commands().copy().execute(PresentationCommands.CopyAction.COPY);
        assertEquals("keep", copied.get());
        var view = tab.diffFiles(); tab.select(find(view, "")); view.selectBefore(true);
        assertEquals("", tab.copiedText()); tab.commands().copy().execute(PresentationCommands.CopyAction.COPY);
        assertEquals("keep", copied.get());
    }
    @Test void replacingRowsClearsThePreviousSourceSelection() {
        var tab = tab(); var bounds = new Rect(0, 0, 80, 20);
        tab.prepare(bounds, true);
        tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
        assertTrue(tab.copiedText().contains("old"));
        tab.resetRows(tab.diffFiles().firstFile());
        assertEquals("", tab.copiedText());
        assertFalse(tab.clearTextSelection());
        assertDoesNotThrow(() -> tab.prepare(bounds, true));
    }
    private static int find(GitDiffFiles view, String text) {
        return java.util.stream.IntStream.range(0, view.size()).filter(i -> view.content(i) != null && view.content(i).text().equals(text))
            .findFirst().orElseThrow();
    }
}
