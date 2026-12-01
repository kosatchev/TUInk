package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.TextInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GitPaletteIntegrationTest {
    @TempDir Path directory;
    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "true, true"})
    void applicationOverlaysBorrowGitFocusWithoutDisablingItsContents(boolean branches, boolean filterFocused) throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.txt", false, List.of("original"))) {
            window.resize(40, 100);
            git(directory, "init", "-b", "main"); git(directory, "add", "document.txt"); git(directory, "commit", "-m", "initial");
            Files.writeString(directory.resolve("document.txt"), "disk change");
            window.controller.openFolder(directory);
            window.command(branches ? TuinkCommand.GIT_BRANCHES : TuinkCommand.GIT_OPEN);
            var sidebar = window.ui.sidebar;
            if (branches) window.await(() -> sidebar.branches.selectionStatus().startsWith("main ·"));
            else window.await(() -> sidebar.git.rows().stream().anyMatch(row -> row.contains("document.txt")));
            // The clean Source also follows the disk edit; settle that update before testing overlay input.
            window.await(() -> window.active().tabSession().model().snapshotLines().equals(List.of("disk change")));
            window.await(() -> sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
            if (filterFocused) {
                window.event(KeyStroke.of(KeyStroke.Key.F, KeyStroke.Modifier.CTRL));
                window.event(new TextInput("main"));
            }
            var rows = statusRows(sidebar.git.rows());
            String selected = branches ? sidebar.branches.selectionStatus() : sidebar.git.selectionStatus();
            String filter = sidebar.branches.filter.text();
            var source = window.active().tabSession().model().snapshotLines();

            window.event(KeyStroke.of(KeyStroke.Key.F5));
            assertTrue(window.menu.isOpen());
            assertTrue(sidebar.focused, "The palette retains ownership for when the overlay closes");
            assertFalse(sidebar.placement.focused());
            assertNotNull(branches ? sidebar.placement.branches() : sidebar.placement.git());
            if (branches && sidebar.branches.placement.field != null) {
                var field = sidebar.branches.placement.field.bounds();
                assertEquals(window.host.styles.windows().inputField(), window.screenStyle(field.y(), field.x() + 1));
            } else if (branches) {
                var bounds = sidebar.placement.branches().bounds();
                int row = java.util.stream.IntStream.range(bounds.y(), bounds.bottomExclusive())
                    .filter(index -> window.screenRow(index).contains("main ★")).findFirst().orElseThrow();
                int column = window.screenRow(row).indexOf("main ★");
                assertEquals(window.host.styles.windows().sidebarSelected(), window.screenStyle(row, column));
            } else {
                var bounds = sidebar.placement.git().bounds();
                int row = java.util.stream.IntStream.range(bounds.y(), bounds.bottomExclusive())
                    .filter(index -> window.screenRow(index).contains("document.txt")).findFirst().orElseThrow();
                assertEquals(window.host.styles.windows().sidebarSelected(), window.screenStyle(row, bounds.rightExclusive() - 1));
            }
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            assertEquals(rows, statusRows(sidebar.git.rows()));
            assertEquals(selected, branches ? sidebar.branches.selectionStatus() : sidebar.git.selectionStatus());
            assertEquals(filter, sidebar.branches.filter.text());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(window.menu.isOpen());
            assertTrue(sidebar.placement.focused());

            window.command(TuinkCommand.DOCUMENT_OPEN);
            assertTrue(java.util.stream.IntStream.range(0, window.height)
                .anyMatch(row -> window.screenRow(row).contains("Open File")));
            assertFalse(sidebar.placement.focused());
            assertNotNull(branches ? sidebar.placement.branches() : sidebar.placement.git());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(java.util.stream.IntStream.range(0, window.height)
                .anyMatch(row -> window.screenRow(row).contains("Open File")));
            window.await(() -> sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
            assertEquals(rows, statusRows(sidebar.git.rows()));
            assertEquals(selected, branches ? sidebar.branches.selectionStatus() : sidebar.git.selectionStatus());
            assertEquals(filterFocused, sidebar.branches.filterFocused);
            assertEquals(filter, sidebar.branches.filter.text());
            assertEquals(source, window.active().tabSession().model().snapshotLines());
        }
    }
    private static List<String> statusRows(List<String> rows) {
        // A periodic refresh may start while the overlay is open; repository contents must stay intact.
        return rows.stream().filter(row -> !row.startsWith("Refreshing")).toList();
    }

    @Test void gitIsAnIndependentThirdPaletteAndItsInputCannotEditTheDocument() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.txt", false, List.of("original"))) {
            window.event(new TextInput("buffer "));
            git(directory, "init", "-b", "main"); git(directory, "add", "document.txt"); git(directory, "commit", "-m", "initial");
            Files.writeString(directory.resolve("document.txt"), "on disk"); git(directory, "add", "document.txt");
            Files.writeString(directory.resolve("document.txt"), "disk after index");
            window.controller.openFolder(directory);
            var source = window.active();
            window.event(KeyStroke.of(KeyStroke.Key.G, KeyStroke.Modifier.ALT));
            window.await(() -> window.ui.sidebar.git.rows().contains("▾ Staged (1)") && window.ui.sidebar.git.rows().contains("▾ Unstaged (1)") && window.ui.fileHistoryAvailable);
            assertEquals(List.of(SidebarState.Content.FOLDERS, SidebarState.Content.SEARCH, SidebarState.Content.GIT, SidebarState.Content.GIT_BRANCHES, SidebarState.Content.HISTORY), window.ui.sidebar.order());
            assertEquals(SidebarState.Content.GIT, window.ui.sidebar.content);
            assertNotNull(window.ui.sidebar.placement.git());
            assertTrue(window.ui.sidebar.git.rows().contains("Unsaved buffers: 1 · separate from disk"));
            String original = source.tabSession().model().getLine(0);
            long revision = source.tabSession().model().revision();
            window.event(new TextInput("not a document edit")); window.event(new PasteEvent("not a paste", false));
            window.command(TuinkCommand.EDIT_UNDO); window.command(TuinkCommand.EDIT_PASTE);
            assertEquals(original, source.tabSession().model().getLine(0)); assertEquals(revision, source.tabSession().model().revision());
            assertEquals("disk after index", Files.readString(directory.resolve("document.txt")));
            window.ui.sidebar.notesMode(true); window.frame();
            assertTrue(window.ui.sidebar.order().contains(SidebarState.Content.GIT));
            window.ui.sidebar.activate(SidebarState.Content.GIT); window.frame();
            assertNotNull(window.ui.sidebar.placement.git());
            window.ui.sidebar.notesMode(false); window.frame();
            window.ui.sidebar.activate(SidebarState.Content.GIT); window.frame();
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE)); assertFalse(window.ui.sidebar.focused);
        }
    }
    @Test void paletteHeadersHaveCompleteKeyboardOrderAndIndependentHeightDividers() throws Exception {
        git(directory, "init", "-b", "main");
        try (var window = new EditorWindowFixture(directory, "document.txt", false, List.of("text"))) {
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.resize(60, 120);
            window.await(() -> window.ui.gitAvailable && window.ui.fileHistoryAvailable && window.ui.sidebar.content == SidebarState.Content.GIT);
            var dock = window.ui.sidebar;
            dock.activate(SidebarState.Content.FOLDERS); dock.headerFocused = true; window.frame();
            for (var expected : List.of(SidebarState.Content.SEARCH, SidebarState.Content.GIT, SidebarState.Content.GIT_BRANCHES, SidebarState.Content.HISTORY, SidebarState.Content.FOLDERS)) {
                window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); assertEquals(expected, dock.content);
            }
            dock.activate(SidebarState.Content.GIT_BRANCHES); dock.activate(SidebarState.Content.HISTORY);
            dock.activate(SidebarState.Content.SEARCH); window.frame();
            assertTrue(dock.placement.header(SidebarState.Content.SEARCH).view() != null);
            assertTrue(dock.placement.heights().size() >= 3);
            var dividerIds = dock.placement.heights().stream().map(SidebarState.HeightDivider::before).toList();
            for (var id : dividerIds) {
                var divider = dock.placement.heights().stream().filter(value -> value.before() == id).findFirst().orElseThrow().view().bounds();
                window.pointer(dev.tuiframe.input.PointerEvent.Kind.PRESS, divider.y(), divider.x() + 2);
                assertTrue(dock.heightStates.get(id).dragging());
                assertEquals(1, dock.heightStates.values().stream().filter(dev.tuiframe.widget.Splitter.State::dragging).count());
                window.pointer(dev.tuiframe.input.PointerEvent.Kind.DRAG, divider.y() + 1, divider.x() + 2);
                window.pointer(dev.tuiframe.input.PointerEvent.Kind.RELEASE, 0, 90);
                assertFalse(dock.heightStates.values().stream().anyMatch(dev.tuiframe.widget.Splitter.State::dragging));
            }
            dock.notesMode(true); dock.activate(SidebarState.Content.GIT); window.frame();
            assertEquals(SidebarState.Content.GIT, dock.content);
            assertNotNull(dock.place(dock.prepareLayout(new Rect(0, 1, 80, 5)), new Rect(0, 0, 80, 6), true));
        }
    }
    private static void git(Path folder, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false",
            "-c", "core.hooksPath=" + folder.resolve("no-hooks")));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", folder.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
}
