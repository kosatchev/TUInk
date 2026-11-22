package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryFileHistory;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileHistoryIntegrationTest {
    @TempDir Path root;

    @Test void logViewCannotSupplyAnEditorBufferButCanCompareCommittedVersions() throws Exception {
        git(root, "init", "-b", "main"); Files.writeString(root.resolve("file.txt"), "logged\n"); commit(root, "LOG_BASE");
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("logged", ""))) {
            window.resize(34, 100); window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            window.await(() -> window.active().uiState().log != null && window.active().uiState().log.view != null);
            var source = window.selected(); window.command(TuinkCommand.FILE_HISTORY);
            var panel = window.ui.sidebar.history; window.await(() -> panel.loaded() == 1);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); assertEquals(source.presentationId(), window.selected().presentationId());
            assertTrue(panel.status().contains("complete Source"));
            window.event(new TextInput("m")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertTrue(screen(window).contains("+ logged"));
            assertEquals("logged\n", Files.readString(window.document));
        }
    }

    @Test void standaloneFileHistoryComparesUnsavedBufferAndPreviousRevisionWithoutChangingSource() throws Exception {
        git(root, "init", "-b", "main");
        Files.writeString(root.resolve("file.txt"), "one\n"); commit(root, "CREATE_FILE");
        Files.writeString(root.resolve("file.txt"), "two\n"); commit(root, "CHANGE_FILE");
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); String head = git(root, "rev-parse", "HEAD").strip();
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("two", ""))) {
            window.resize(34, 100); var source = window.active(); window.event(new TextInput("draft "));
            long revision = source.tabSession().model().revision();
            assertNull(window.ui.project.root());
            window.command(TuinkCommand.FILE_HISTORY); var panel = window.ui.sidebar.history;
            window.await(() -> panel.loaded() == 2);
            assertEquals(30, window.ui.sidebar.preferredWidth); assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.CURRENT, panel.mode());
            assertTrue(screen(window).contains("Compare:")); assertTrue(screen(window).contains("CHANGE_FILE"));
            int node = row(window, "CHANGE_FILE");
            assertEquals(window.screenStyle(node, 2), window.screenStyle(node + 1, 2));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            var current = (FileHistoryDiffTab) window.selected();
            assertTrue(current.diffFiles().fileDiff(0).rows().stream().anyMatch(value -> value.marker() == '+' && value.text().equals("draft two")));
            assertTrue(current.diffFiles().fileDiff(0).rows().stream().anyMatch(value -> value.marker() == '-' && value.text().equals("two")));
            assertEquals(revision, source.tabSession().model().revision());
            window.command(TuinkCommand.FILE_HISTORY); window.event(new TextInput("m"));
            assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.PREVIOUS, panel.mode());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.selected() instanceof FileHistoryDiffTab && window.selected() != current);
            var previous = (FileHistoryDiffTab) window.selected();
            assertTrue(previous.diffFiles().fileDiff(0).rows().stream().anyMatch(value -> value.marker() == '-' && value.text().equals("one")));
            assertTrue(previous.diffFiles().fileDiff(0).rows().stream().anyMatch(value -> value.marker() == '+' && value.text().equals("two")));
            assertFalse(previous.diffFiles().fileDiff(0).rows().stream().anyMatch(value -> value.text().contains("draft")));
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git(root, "rev-parse", "HEAD").strip());
            assertEquals("two\n", Files.readString(root.resolve("file.txt")));
            window.command(TuinkCommand.TAB_CLOSE); window.command(TuinkCommand.TAB_CLOSE); window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("two", ""), source.tabSession().model().snapshotLines());
        }
    }
    @Test void viewDropdownCoversLocalBranchesAndLatestVersionsCompareWithHiddenPredecessors() throws Exception {
        git(root, "init", "-b", "main"); Files.writeString(root.resolve("file.txt"), "base\n"); commit(root, "BASE");
        git(root, "checkout", "-b", "topic"); Files.writeString(root.resolve("file.txt"), "topic\n"); commit(root, "TOPIC");
        git(root, "checkout", "main"); Files.writeString(root.resolve("file.txt"), "main\n"); commit(root, "MAIN");
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); String head = git(root, "rev-parse", "HEAD");
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("main", ""))) {
            window.resize(38, 100); window.event(new TextInput("draft ")); var source = window.active();
            long revision = source.tabSession().model().revision();
            window.command(TuinkCommand.FILE_HISTORY); window.ui.sidebar.maximized = SidebarState.Content.HISTORY; window.frame();
            var panel = window.ui.sidebar.history; window.await(() -> panel.loaded() == 2);
            assertEquals(RepositoryFileHistory.View.CURRENT, panel.view());
            for (var view : List.of(RepositoryFileHistory.View.ALL_LOCAL, RepositoryFileHistory.View.LATEST_LOCAL)) {
                var bounds = window.ui.sidebar.placement.history().bounds();
                window.pointer(PointerEvent.Kind.PRESS, bounds.y(), bounds.x() + 10);
                window.pointer(PointerEvent.Kind.RELEASE, bounds.y(), bounds.x() + 10);
                assertTrue(window.ui.sidebar.placement.history().popupOpen());
                window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
                window.await(() -> panel.view() == view && panel.loaded() == (view == RepositoryFileHistory.View.ALL_LOCAL ? 3 : 2));
                assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.CURRENT, panel.mode());
            }
            window.event(KeyStroke.of(KeyStroke.Key.TAB)); window.event(KeyStroke.of(KeyStroke.Key.TAB));
            historySelect(window, row -> row.entry() != null && row.entry().entry().commit().subject().equals("TOPIC"));
            window.event(new TextInput("m")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertTrue(screen(window).contains("- base") && screen(window).contains("+ topic"), screen(window));
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertEquals("main\n", Files.readString(window.document));
        }
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git(root, "rev-parse", "HEAD"));
    }
    @Test void activeTabSwitchesBetweenRepositoriesAndUntitledClearsOldCommits() throws Exception {
        git(root, "init", "-b", "main"); Files.writeString(root.resolve("first.txt"), "first\n"); commit(root, "FIRST_HISTORY");
        Path nested = Files.createDirectory(root.resolve("nested")); git(nested, "init", "-b", "main");
        Files.writeString(nested.resolve("second.txt"), "second\n"); commit(nested, "SECOND_HISTORY");
        try (var window = new EditorWindowFixture(root, "first.txt", false, List.of("first", ""))) {
            window.resize(34, 100); window.controller.openFolder(root); window.command(TuinkCommand.FILE_HISTORY);
            var panel = window.ui.sidebar.history; window.await(() -> subjects(panel).equals(Set.of("FIRST_HISTORY")));
            window.command(TuinkCommand.UI_ESCAPE); window.command(TuinkCommand.TAB_NEW);
            assertEquals(0, panel.loaded()); assertNull(panel.target());
            window.controller.openInitialPath(nested.resolve("second.txt"), dev.tuink.editor.storage.DocumentOpenMode.DETECT);
            window.await(() -> subjects(panel).equals(Set.of("SECOND_HISTORY")));
            assertEquals(nested.toUri().toString(), panel.target().context().location().workTree());
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.await(() -> subjects(panel).equals(Set.of("FIRST_HISTORY")));
            assertEquals(root.toUri().toString(), panel.target().context().location().workTree());
        }
    }
    @Test void modeIsKeyboardAndMouseAccessibleAndSurvivesMenusCollapseAndResize() throws Exception {
        git(root, "init", "-b", "main"); Files.writeString(root.resolve("file.txt"), "text\n"); commit(root, "VISIBLE_COMMIT");
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("text", ""))) {
            window.resize(34, 100); window.command(TuinkCommand.FILE_HISTORY);
            var panel = window.ui.sidebar.history; window.await(() -> panel.loaded() == 1);
            var bounds = window.ui.sidebar.placement.history().bounds();
            window.pointer(PointerEvent.Kind.PRESS, bounds.y() + 1, bounds.x() + 10);
            window.pointer(PointerEvent.Kind.RELEASE, bounds.y() + 1, bounds.x() + 10);
            assertTrue(window.ui.sidebar.placement.history().popupOpen());
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.PREVIOUS, panel.mode());
            window.event(KeyStroke.of(KeyStroke.Key.TAB)); assertFalse(panel.modeFocused);
            window.event(KeyStroke.of(KeyStroke.Key.TAB, KeyStroke.Modifier.SHIFT)); assertTrue(panel.modeFocused);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_UP)); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.CURRENT, panel.mode());
            window.event(KeyStroke.of(KeyStroke.Key.F4)); assertTrue(window.menu.isOpen());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.resize(8, 34); window.resize(34, 100);
            assertEquals(1, panel.loaded()); assertTrue(screen(window).contains("VISIBLE_COMMIT"));
            bounds = window.ui.sidebar.placement.history().bounds();
            window.pointer(PointerEvent.Kind.PRESS, bounds.y() + 1, bounds.x() + 10);
            window.pointer(PointerEvent.Kind.RELEASE, bounds.y() + 1, bounds.x() + 10);
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.PREVIOUS, panel.mode());
        }
    }
    @Test void aSourceRetargetedToAnotherFileCannotSupplyTheCurrentSideOfAnOldDiff() throws Exception {
        git(root, "init", "-b", "main"); Files.writeString(root.resolve("file.txt"), "original\n");
        Files.writeString(root.resolve("other.txt"), "other\n"); commit(root, "BOTH_FILES");
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("original", ""))) {
            var source = window.active().documentSession().document();
            window.resize(34, 100); window.command(TuinkCommand.FILE_HISTORY);
            var panel = window.ui.sidebar.history; window.await(() -> panel.loaded() == 1);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            var oldDiff = window.selected();
            Path other = root.resolve("other.txt"); byte[] bytes = Files.readAllBytes(other);
            var baseline = new dev.tuink.storage.jvm.FileBaseline(other,
                HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)), bytes.length);
            var binding = new dev.tuink.editor.storage.ResourceBinding(dev.tuink.storage.jvm.JvmDocumentStorage.resource(other),
                dev.tuink.editor.storage.SaveDisposition.REPLACE_EXISTING, baseline);
            assertTrue(source.relocateResource(source.binding(), binding)); window.frame();
            window.command(TuinkCommand.FILE_HISTORY); window.await(() -> panel.loaded() == 1);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertSame(oldDiff, window.selected()); assertTrue(panel.status().contains("complete Source"));
        }
    }
    @Test void gitAndLocalVersionsCoexistAndMarkedPairsWorkInEitherDirection() throws Exception {
        git(root, "init", "-b", "main"); Files.writeString(root.resolve("file.txt"), "one\n"); commit(root, "ONE");
        Files.writeString(root.resolve("file.txt"), "two\n"); commit(root, "TWO");
        String head = git(root, "rev-parse", "HEAD"); byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("two", ""))) {
            window.resize(40, 120); window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            var source = window.active(); window.event(new TextInput("local ")); window.command(TuinkCommand.DOCUMENT_SAVE);
            window.await(() -> !window.documentIo.busy() && !source.documentSession().document().io().busy());
            window.command(TuinkCommand.FILE_HISTORY); var panel = window.ui.sidebar.history;
            window.await(() -> panel.loaded() == 2);
            java.util.function.Predicate<FileHistoryPanel.Row> local = value -> value.local() != null && value.local().id() == 2;
            java.util.function.Predicate<FileHistoryPanel.Row> git = value -> value.entry() != null && value.entry().entry().commit().subject().equals("ONE");
            historySelect(window, local); window.event(new TextInput("a"));
            historySelect(window, git); window.event(new TextInput("b"));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertTrue(screen(window).contains("- local two") && screen(window).contains("+ one"), screen(window));
            window.command(TuinkCommand.TAB_CLOSE); window.command(TuinkCommand.FILE_HISTORY);
            historySelect(window, git); window.event(new TextInput("a"));
            historySelect(window, local); window.event(new TextInput("b"));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertTrue(screen(window).contains("- one") && screen(window).contains("+ local two"), screen(window));
            assertEquals(List.of("local two", ""), source.tabSession().model().snapshotLines()); assertFalse(source.state().isDirty());
            assertEquals("local two\n", Files.readString(window.document));
            assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git(root, "rev-parse", "HEAD"));
        }
    }
    private static void historySelect(EditorWindowFixture window, java.util.function.Predicate<FileHistoryPanel.Row> match) {
        var panel = window.ui.sidebar.history;
        int target = java.util.stream.IntStream.range(0, panel.rows().size()).filter(i -> !panel.rows().get(i).metadata() && match.test(panel.rows().get(i))).findFirst().orElseThrow();
        window.event(KeyStroke.of(KeyStroke.Key.HOME));
        for (int i = 0; panel.selectedIndex() < target && i < panel.rows().size(); i++) window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertEquals(target, panel.selectedIndex());
    }
    private static Set<String> subjects(FileHistoryPanel panel) {
        var subjects = new HashSet<String>();
        for (var row : panel.rows()) if (row.entry() != null) subjects.add(row.entry().entry().commit().subject());
        return subjects;
    }
    private static int row(EditorWindowFixture window, String text) {
        for (int y = 0; y < window.height; y++) if (window.screenRow(y).contains(text)) return y;
        fail(screen(window)); return -1;
    }
    private static String screen(EditorWindowFixture window) {
        var result = new StringBuilder(); for (int y = 0; y < window.height; y++) result.append(window.screenRow(y)).append('\n'); return result.toString();
    }
    private static void commit(Path directory, String subject) throws Exception { git(directory, "add", "."); git(directory, "commit", "-m", subject); }
    private static String git(Path directory, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks"))); command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
}
