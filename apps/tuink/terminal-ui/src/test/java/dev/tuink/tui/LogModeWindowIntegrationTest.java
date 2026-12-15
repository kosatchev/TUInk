package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.runtime.TuiEventLoop;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.editor.format.DocumentEncoding;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.*;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Real window routing and file-backed workers; no log controller shortcuts replace user input. */
class LogModeWindowIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void exactSearchAndFindKeepPastedTabs(boolean clipboard) throws Exception {
        String query = "foo\tbar";
        try (var window = new EditorWindowFixture(directory, "events.log", false, List.of("foo bar", query))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            window.host.clipboard.setText(query);
            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            if (clipboard) window.command(TuinkCommand.EDIT_PASTE);
            else window.event(new PasteEvent(query, false));
            assertEquals(query, log.browser.field.text());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> log.browser.browsing() && !log.browser.reading());
            assertTrue(screen(window).contains("байт 8 / 15"), () -> screen(window));

            window.command(TuinkCommand.SEARCH_OPEN);
            if (clipboard) window.command(TuinkCommand.EDIT_PASTE);
            else window.event(new PasteEvent(query, false));
            assertEquals(query, log.query.text());
            assertEquals(query, log.search.query());
        }
    }

    @ParameterizedTest
    @EnumSource(value = KeyStroke.Key.class, names = {"L", "T"})
    void logPromptRejectsInvalidPasteWithoutSubmittingItsPreviousValue(KeyStroke.Key key) throws Exception {
        try (var window = new EditorWindowFixture(directory, "events.log", false, List.of("first", "last"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            String original = key == KeyStroke.Key.L ? "1" : "first";
            window.event(KeyStroke.of(key, KeyStroke.Modifier.CTRL));
            window.event(new TextInput(original));
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.host.clipboard.setText("x".repeat(4095) + "😀");
            window.event(KeyStroke.of(KeyStroke.Key.V, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("4096"), () -> screen(window));
            assertEquals(original, log.browser.field.selectedText());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertTrue(log.browser.prompting());
            assertFalse(log.browser.reading());
            assertFalse(log.browser.browsing());
            assertEquals(original, log.browser.field.selectedText());

            window.event(new PasteEvent("x".repeat(4097), false));
            assertTrue(screen(window).contains("4096"));
            window.event(new PasteEvent("partial", true));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertTrue(log.browser.prompting());
            assertEquals(original, log.browser.field.selectedText());
            window.host.clipboard.setText("a\r\nb");
            window.command(TuinkCommand.EDIT_PASTE);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertTrue(screen(window).contains("Нужна одна строка"));
            assertEquals(original, log.browser.field.selectedText());
            String limit = "😀".repeat(2048);
            window.host.clipboard.setText(limit);
            window.event(KeyStroke.of(KeyStroke.Key.V, KeyStroke.Modifier.CTRL));
            assertEquals(limit, log.browser.field.text());
            assertFalse(log.browser.field.hasSelection());
            assertFalse(screen(window).contains("4096"));
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.event(new TextInput(key == KeyStroke.Key.L ? "6" : "last"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> log.browser.browsing() && !log.browser.reading());
            assertTrue(screen(window).contains("байт 6 / 10"), () -> screen(window));
        }
    }

    @Test void findAdmitsTheResultOfReplacingASelectionForTypingAndTerminalPaste() throws Exception {
        try (var window = new EditorWindowFixture(directory, "events.log", false, List.of("first", "last"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new PasteEvent("x".repeat(4096), false));
            window.command(TuinkCommand.EDIT_SELECT_ALL);
            window.event(new TextInput("F"));
            assertEquals("F", log.query.text());
            assertEquals("F", log.search.query());

            window.command(TuinkCommand.EDIT_SELECT_ALL);
            window.event(new TextInput("y".repeat(3000)));
            window.command(TuinkCommand.EDIT_SELECT_ALL);
            String next = "😀".repeat(2048);
            window.event(new PasteEvent(next, false));
            assertEquals(next, log.query.text());
            assertEquals(next, log.search.query());
            assertFalse(log.query.hasSelection());
        }
    }

    @Test void findRejectsOversizeOrTruncatedInputWithoutLosingTheSelection() throws Exception {
        try (var window = new EditorWindowFixture(directory, "events.log", false, List.of("text"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("original"));
            window.command(TuinkCommand.EDIT_SELECT_ALL);
            window.event(new PasteEvent("x".repeat(4095) + "😀", false));
            assertEquals("original", log.query.selectedText());
            window.event(new PasteEvent("partial", true));
            assertEquals("original", log.query.selectedText());
            assertEquals("original", log.search.query());
            window.host.clipboard.setText("z".repeat(4096));
            window.command(TuinkCommand.EDIT_PASTE);
            assertEquals("z".repeat(4096), log.search.query());
        }
    }

    @Test void openingAnOrdinaryDocumentFromALogPreservesTheFollowingTab() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var next = Files.writeString(directory.resolve("z-note.txt"), "second");
            openLastFile(window, next);
            assertNull(window.active().uiState().log);
            assertEquals(List.of("second"), window.active().tabSession().model().snapshotLines());
            assertEquals(2, window.tabs.size());
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(log, window.active().uiState().log);
            append(window.document, "still following");
            log.refreshNow();
            pump(window, () -> screen(window).contains("still following"));
        }
    }

    @Test void anOversizeLogNeverReceivesAnotherDocumentsPreviewOrHistory() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            var log = openOversizeLog(window);
            int originalHead = log.ranges.available().headCount();
            var next = Files.writeString(directory.resolve("z-note.txt"), "OTHER-ONLY\n" + ("x".repeat(80) + "\n").repeat(97000));
            int tabs = window.tabs.size();
            openLastFile(window, next);
            assertEquals(tabs + 1, window.tabs.size());
            assertNull(window.active().uiState().log);
            assertEquals("OTHER-ONLY", window.active().tabSession().model().getLine(0));
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(log, window.active().uiState().log);
            assertEquals(originalHead, log.ranges.available().headCount());
            assertTrue(log.sizeLimited());
        }
    }

    @Test void encodingQuestionAndCancellationBelongToTheNewFileOnly() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var next = Files.write(directory.resolve("z-ambiguous.txt"),
                new byte[] {(byte) 0xff, (byte) 0xfe, 0, 0, 65, 0, 0, 0});
            openLastFile(window, next);
            assertTrue(screen(window).contains("Ambiguous:"), () -> screen(window));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertSame(log, window.active().uiState().log);
            assertTrue(log.baseReady());
            assertNull(log.failure());
            append(window.document, "after cancel");
            log.refreshNow();
            pump(window, () -> screen(window).contains("after cancel"));
        }
    }

    @Test void reopeningAnOversizeLogReusesItsReaderEvenFromAnotherTab() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            var log = openOversizeLog(window);
            int count = window.tabs.size();
            Path file = directory.resolve("first.log");
            openLastFile(window, file);
            assertEquals(count, window.tabs.size());
            assertSame(log, window.active().uiState().log);
            window.command(TuinkCommand.TAB_NEW);
            window.event(new TextInput("draft"));
            var draft = window.active();
            openLastFile(window, file);
            assertEquals(count + 1, window.tabs.size());
            assertSame(log, window.active().uiState().log);
            assertEquals("draft", draft.tabSession().model().getLine(0));
        }
    }

    @Test void aRotatedLogKeepsItsPathThroughSaveAsReopenAndDisable() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            var log = openOversizeLog(window);
            int count = window.tabs.size();
            Path file = directory.resolve("first.log");
            Files.move(file, directory.resolve("archived.log"));
            Files.writeString(file, "replacement");
            log.refreshNow();
            pump(window, () -> screen(window).contains("replacement"));
            window.command(TuinkCommand.TAB_NEW);
            window.event(new TextInput("draft"));
            SaveWorkflowIntegrationTest.submitFilename(window, file);
            assertTrue(String.valueOf(window.notification.message).contains("already open in tab"), () -> screen(window));
            assertEquals("replacement", Files.readString(file));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            openLastFile(window, file);
            assertEquals(count + 1, window.tabs.size());
            assertSame(log, window.active().uiState().log);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> window.active().uiState().log == null);
            assertEquals("replacement", window.active().tabSession().model().getLine(0));
            openLastFile(window, file);
            assertEquals(count + 1, window.tabs.size());
        }
    }

    @Test void disablingLogRefusesAReplacementAlreadyOwnedByAnotherEditor() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        try (var window = new EditorWindowFixture(directory, false, List.of("existing editor"))) {
            var log = openOversizeLog(window);
            Path file = directory.resolve("first.log");
            Files.move(file, directory.resolve("archived.log"));
            Files.createLink(file, window.document);
            log.refreshNow();
            pump(window, () -> screen(window).contains("existing editor"));
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> log.failure() != null);
            assertTrue(log.failure().contains("already open"), log.failure());
            assertSame(log, window.active().uiState().log);
            assertNull(window.active().state().getCurrentResource());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"original", "replacement"})
    void disablingBoundLogChecksOtherEditorsEvenWhenRotatedBytesMatch(String replacement) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        try (var window = new EditorWindowFixture(directory, "app.log", false, List.of("original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            long generation = log.view.latest().generation();
            Path other = Files.writeString(directory.resolve("z.txt"), replacement);
            openLastFile(window, other);
            window.command(TuinkCommand.TAB_PREVIOUS);
            Files.move(window.document, directory.resolve("archive"));
            Files.createLink(window.document, other);
            log.refreshNow();
            pump(window, () -> log.view.latest().generation() > generation);

            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> log.failure() != null || window.active().uiState().log == null);
            assertSame(log, window.active().uiState().log);
            assertTrue(log.failure().contains("already open"), log.failure());
            assertEquals("original", window.active().tabSession().model().getLine(0));
            window.command(TuinkCommand.TAB_NEXT);
            window.command(TuinkCommand.TAB_CLOSE);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> window.active().uiState().log == null);
            assertEquals(replacement, window.active().tabSession().model().getLine(0));
            assertTrue(Files.isSameFile(window.document, other));
        }
    }

    @Test void openingAnotherOversizeLogKeepsBothReaders() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            var first = openOversizeLog(window);
            var next = oversizeFile("z-second.log", "SECOND-TAIL");
            int tabs = window.tabs.size();
            openLastFile(window, next);
            assertEquals(tabs + 1, window.tabs.size());
            var second = window.active().uiState().log;
            assertNotNull(second);
            assertNotSame(first, second);
            pump(window, () -> screen(window).contains("SECOND-TAIL"));
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(first, window.active().uiState().log);
            pump(window, () -> screen(window).contains("FIRST-TAIL"));
        }
    }

    private Path oversizeFile(String name, String tail) throws IOException {
        Path path = directory.resolve(name);
        try (var out = new java.io.RandomAccessFile(path.toFile(), "rw")) {
            out.writeBytes("first line\n".repeat(220));
            out.seek(JvmDocumentStorage.MAX_DOCUMENT_BYTES);
            out.writeBytes("\n" + tail + "\n");
        }
        return path;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void explorerRenameFollowsTheDocumentAcrossUndoAndRedo(boolean folder) throws Exception {
        Path parent = Files.createDirectory(directory.resolve("logs"));
        try (var window = new EditorWindowFixture(directory, "logs/live.txt", false, List.of("start"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            awaitLog(window);
            Path moved = folder ? directory.resolve("archive/live.txt") : parent.resolve("moved.txt");
            if (folder) window.command(TuinkCommand.TAB_NEW);
            rename(window, folder ? parent : window.document, folder ? "archive" : "moved.txt");
            if (folder) window.command(TuinkCommand.TAB_PREVIOUS);
            assertFollowing(window, moved, "after-rename");
            window.command(TuinkCommand.EXPLORER_UNDO);
            assertFollowing(window, window.document, "after-undo");
            window.command(TuinkCommand.EXPLORER_REDO);
            assertFollowing(window, moved, "after-redo");
            if (!folder) Files.writeString(window.document, "replacement");
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> window.active().uiState().log == null);
            assertEquals(moved, JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()));
            assertEquals("after-redo", window.active().tabSession().model().snapshotLines().getLast());
        }
    }

    @Test void renamingAnOversizeLogKeepsFollowingWithoutBindingAnEmptyEditor() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            openOversizeLog(window);
            Path before = directory.resolve("first.log");
            Path moved = directory.resolve("moved.log");
            rename(window, before, "moved.log");
            Files.writeString(before, "replacement");
            assertFollowing(window, moved, "moved-tail");
            pump(window, () -> window.active().uiState().log.sizeLimited());
            assertNull(window.active().state().getCurrentResource());
            assertFalse(window.active().state().isDirty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletingALogKeepsItsLastBytesAsADraftEvenAfterThePathIsReused(boolean folder) throws Exception {
        Path parent = Files.createDirectory(directory.resolve("logs"));
        try (var window = new EditorWindowFixture(directory, "logs/live.txt", false, List.of("start"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            append(window.document, "visible");
            log.refreshNow();
            pump(window, () -> screen(window).contains("visible"));
            append(window.document, "not-yet-polled");
            delete(window, folder ? parent : window.document);
            pump(window, () -> window.controller.explorerFileDialog() == null && !window.documentIo.busy());
            assertFalse(Files.exists(window.document));
            Files.createDirectories(parent);
            Files.writeString(window.document, "replacement");
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            window.frame();
            assertNull(window.active().uiState().log);
            assertNull(window.active().state().getCurrentResource());
            assertTrue(window.active().state().isDirty());
            assertEquals(List.of("start", "visible", "not-yet-polled"), window.active().tabSession().model().snapshotLines());
            window.command(TuinkCommand.DOCUMENT_SAVE);
            assertTrue(window.active().uiState().modalState.isSaveAs());
            Path copy = directory.resolve("rescue.txt");
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.event(new TextInput(copy.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> !window.documentIo.busy() && window.active().uiState().modalState.isNone());
            assertEquals("start\nvisible\nnot-yet-polled", Files.readString(copy));
            assertEquals("replacement", Files.readString(window.document));
        }
    }

    @Test void removalRequiresACompleteDraftBeforeTouchingTheFile() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("first"))) {
            var log = openOversizeLog(window);
            var path = directory.resolve("first.log");
            delete(window, path);
            pump(window, () -> !window.documentIo.busy());
            assertTrue(Files.exists(path));
            assertSame(log, window.active().uiState().log);
            assertTrue(window.controller.explorerFileDialog().error.contains("Close the log"));
            assertFalse(window.active().state().isDirty());
        }
    }

    private void delete(EditorWindowFixture window, Path path) throws Exception {
        beginFileAction(window, path, TuinkCommand.EXPLORER_DELETE);
        var dialog = window.controller.explorerFileDialog();
        for (int i = 0; i < 5 && dialog.focus.focused().orElse(null) != ExplorerFileDialogView.Target.APPLY; i++)
            window.event(KeyStroke.of(KeyStroke.Key.TAB));
        assertEquals(ExplorerFileDialogView.Target.APPLY, dialog.focus.focused().orElseThrow());
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }

    private void beginFileAction(EditorWindowFixture window, Path path, TuinkCommand action) throws Exception {
        window.controller.openFolder(directory);
        window.await(() -> !window.ui.sidebar.tree.loading());
        window.ui.sidebar.tree.reveal(path);
        window.await(() -> !window.ui.sidebar.tree.loading() && window.ui.sidebar.tree.selectedEntry() != null
            && path.equals(window.ui.sidebar.tree.selectedEntry().path()));
        window.command(action);
        window.await(() -> window.controller.explorerFileDialog() != null
            && window.controller.explorerFileDialog().inspected != null && !window.documentIo.busy());
    }

    private void rename(EditorWindowFixture window, Path path, String name) throws Exception {
        beginFileAction(window, path, TuinkCommand.EXPLORER_RENAME);
        window.event(new TextInput(name));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        pump(window, () -> window.controller.explorerFileDialog() == null && !window.documentIo.busy());
    }

    private static void assertFollowing(EditorWindowFixture window, Path path, String marker) throws IOException {
        pump(window, () -> !window.documentIo.busy() && window.active().uiState().log != null
            && path.equals(JvmDocumentStorage.pathOf(window.active().uiState().log.resource)));
        append(path, marker);
        window.active().uiState().log.refreshNow();
        pump(window, () -> screen(window).contains(marker));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void savingALinkedPreviewAdmitsTheLatestLogBeforeWriting(boolean saveAs) throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            append(window.document, "last line");
            log.refreshNow();
            pump(window, () -> screen(window).contains("last line"));
            window.command(TuinkCommand.TAB_NEXT);
            assertInstanceOf(PreviewTab.class, window.selected());
            window.command(saveAs ? TuinkCommand.DOCUMENT_SAVE_AS : TuinkCommand.DOCUMENT_SAVE);
            Path target = saveAs ? directory.resolve("copy.md") : window.document;
            if (saveAs) {
                pump(window, () -> window.selected().uiState().modalState.isSaveAs());
                window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
                window.event(new TextInput(target.toString()));
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            }
            pump(window, () -> window.active().uiState().log == null && !window.documentIo.busy()
                && window.selected().uiState().modalState.isNone() && Files.exists(target));
            assertInstanceOf(PreviewTab.class, window.selected());
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            assertNull(window.active().uiState().log);
            assertEquals(target, JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()));
            assertEquals(List.of("# original", "last line"), window.active().tabSession().model().snapshotLines());
            assertEquals("# original\nlast line", Files.readString(target));
            assertEquals("# original\nlast line", Files.readString(window.document));
        }
    }

    @ParameterizedTest
    @EnumSource(value = TuinkCommand.class, names = {"TAB_CLOSE", "DOCUMENT_SAVE", "DOCUMENT_SAVE_AS", "VIEW_TOGGLE_LOG"})
    void leavingLogWaitsForTheLastCharacterAndAllowsRetry(TuinkCommand action) throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            if (action == TuinkCommand.DOCUMENT_SAVE || action == TuinkCommand.DOCUMENT_SAVE_AS)
                window.command(TuinkCommand.TAB_NEXT);
            Files.write(window.document, new byte[] {(byte) 0xe2, (byte) 0x82}, StandardOpenOption.APPEND);
            window.command(action);
            pump(window, () -> !log.exiting() && log.failure() != null);
            assertTrue(log.failure().contains("incomplete character"));
            assertSame(log, window.active().uiState().log);
            assertEquals(2, window.context.presentations().size());
            assertTrue(window.selected().uiState().modalState.isNone());

            Files.write(window.document, new byte[] {(byte) 0xac}, StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("# original€"));
            assertNull(log.failure(), "The completed character should clear its warning before retry");
            assertFalse(log.status("live").contains("incomplete character"));
            window.command(action);
            pump(window, () -> window.active().uiState().log == null);
            assertEquals(List.of("# original€"), window.active().tabSession().model().snapshotLines());
            assertEquals("# original€", Files.readString(window.document));
            assertEquals(action == TuinkCommand.DOCUMENT_SAVE_AS, window.selected().uiState().modalState.isSaveAs());
        }
    }

    @Test void f5RetriesTheTailWithoutLeavingLogOrOpeningTheMenu() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.ui.logRefreshIntervalMsSetting = 2000;
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            long originalSize = Files.size(window.document);
            Files.write(window.document, new byte[] {'\n', (byte) 0xff}, StandardOpenOption.APPEND);
            Files.writeString(window.document, "x".repeat(80), StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> log.failure() != null);
            assertTrue(log.canRetry());
            try (var file = java.nio.channels.FileChannel.open(window.document, StandardOpenOption.WRITE)) {
                file.write(java.nio.ByteBuffer.wrap(new byte[] {'Z'}), originalSize + 1);
            }
            window.event(KeyStroke.of(KeyStroke.Key.F5));
            assertFalse(window.menu.isOpen());
            pump(window, () -> log.failure() == null && log.lastCompleteDraft() != null);
            assertEquals("Z" + "x".repeat(80), log.view.latest().lines().getLast());
            assertSame(log, window.active().uiState().log);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> window.active().uiState().log == null);
            assertEquals(Files.readAllLines(window.document), window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void retryAfterAnInvalidMiddleRewriteRefreshesBothHistoryAndTheResidentSearchText() throws Exception {
        String header = "x".repeat(90);
        String footer = "y".repeat(90);
        var lines = List.of(header, "ORIGINAL", footer);
        try (var window = new EditorWindowFixture(directory, "document.md", false, lines)) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            try (var file = java.nio.channels.FileChannel.open(window.document, StandardOpenOption.WRITE)) {
                file.write(java.nio.ByteBuffer.wrap(new byte[] {(byte) 0xff}), header.length() + 1);
                window.command(TuinkCommand.TAB_CLOSE);
                pump(window, log::canRetry);
                append(window.document, "ADDED");
                log.refreshNow();
                pump(window, () -> log.view.latest().lines().contains("ADDED"));
                assertSame(TabContent.UNAVAILABLE, log.searchContent());
                assertNull(log.lastCompleteDraft());
                assertNull(log.previewSource());
                window.event(KeyStroke.of(KeyStroke.Key.F5));
                pump(window, log::canRetry);
                assertNull(log.lastCompleteDraft());
                file.write(java.nio.ByteBuffer.wrap("REPAIRED".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    header.length() + 1);
            }
            window.event(KeyStroke.of(KeyStroke.Key.F5));
            pump(window, () -> !log.exiting() && log.failure() == null);
            assertSame(log, window.active().uiState().log);
            assertEquals(lines, window.active().tabSession().model().snapshotLines());
            assertEquals("REPAIRED", log.searchContent().residentLogText().lineText(1).toString());
            assertNotNull(log.lastCompleteDraft());
            window.command(TuinkCommand.TAB_NEXT);
            pump(window, () -> screen(window).contains("REPAIRED") && screen(window).contains("ADDED"));
            assertFalse(screen(window).contains("ORIGINAL"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = KeyStroke.Key.class, names = {"L", "T"})
    void aVerifiedRepairKeepsTheOldPageHistoricalUntilANewSeek(KeyStroke.Key key) throws Exception {
        String header = "x".repeat(90);
        var lines = List.of(header, "ORIGINAL", "y".repeat(90));
        try (var window = new EditorWindowFixture(directory, "document.md", false, lines)) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, key, key == KeyStroke.Key.L ? "0" : "ORIGINAL");
            pump(window, log.browser::browsing);
            assertTrue(log.searchContent().complete());
            try (var file = java.nio.channels.FileChannel.open(window.document, StandardOpenOption.WRITE)) {
                file.write(java.nio.ByteBuffer.wrap(new byte[] {(byte) 0xff}), header.length() + 1);
                window.command(TuinkCommand.TAB_CLOSE);
                pump(window, log::canRetry);
                assertEquals(TabContent.Window.PREVIOUS, log.searchContent().window());
                file.write(java.nio.ByteBuffer.wrap("REPAIRED".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    header.length() + 1);
            }
            window.event(KeyStroke.of(KeyStroke.Key.F5));
            pump(window, () -> !log.exiting() && log.failure() == null && log.view.latest().lines().contains("REPAIRED"));
            var old = log.searchContent();
            assertEquals(TabContent.Window.PREVIOUS, old.window());
            assertNull(old.residentLogText());
            assertTrue(screen(window).contains("снимок"), () -> screen(window));
            assertTrue(screen(window).contains("ORIGINAL"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "ORIGINAL");
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs · partial · old window"));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> log.searchOpen && screen(window).contains("ORIGINAL"));
            window.command(TuinkCommand.UI_ESCAPE);
            submit(window, key, key == KeyStroke.Key.L ? "0" : "REPAIRED");
            pump(window, () -> !log.browser.promptingOrReading());
            assertTrue(screen(window).contains("REPAIRED"), () -> screen(window));
            assertFalse(screen(window).contains("ORIGINAL"));
            assertTrue(log.searchContent().complete());
        }
    }

    @Test void livePreviewDisplaysAndCopiesCompleteLogRevisionsWhileTheEditorStaysUntouched() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var editor = window.active().tabSession().model();
            long revision = editor.revision();
            window.command(TuinkCommand.TAB_NEXT);
            pump(window, () -> screen(window).contains("original") && window.selected().uiState().preview.ready());
            append(window.document, "FIRST_NEW");
            log.refreshNow();
            pump(window, () -> screen(window).contains("FIRST_NEW"));
            window.command(TuinkCommand.EDIT_COPY);
            assertTrue(window.host.clipboard.text().contains("FIRST_NEW"));
            var replacement = Files.writeString(directory.resolve("other.md"), "# AFTER_ROTATION");
            Files.move(replacement, window.document, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.refreshNow();
            pump(window, () -> screen(window).contains("AFTER_ROTATION"));
            assertFalse(screen(window).contains("FIRST_NEW"));
            window.command(TuinkCommand.EDIT_COPY);
            assertTrue(window.host.clipboard.text().contains("AFTER_ROTATION"));
            assertFalse(window.host.clipboard.text().contains("FIRST_NEW"));
            assertEquals(revision, editor.revision());
            assertEquals(List.of("# original"), editor.snapshotLines());
            assertSame(log, window.active().uiState().log);
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> window.active().uiState().log == null);
            window.command(TuinkCommand.TAB_NEXT);
            pump(window, () -> screen(window).contains("AFTER_ROTATION"));
            assertEquals(window.active().documentId(), window.selected().uiState().preview.acceptedEnvelope().text().documentId());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closingLogSourceRetainsTheLastCompleteTextInPreview(boolean removed) throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.ui.autoReloadUnmodifiedFilesSetting = removed;
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var replacement = Files.writeString(directory.resolve("other.md"), "# current\r\nnew line");
            Files.move(replacement, window.document, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.refreshNow();
            window.command(TuinkCommand.TAB_NEXT);
            pump(window, () -> screen(window).contains("new line"));
            window.command(TuinkCommand.TAB_PREVIOUS);
            if (removed) Files.delete(window.document);
            else append(window.document, "before close");
            window.command(TuinkCommand.TAB_CLOSE);
            pump(window, () -> window.context.presentations().size() == 1 && window.selected() instanceof PreviewTab
                && screen(window).contains(removed ? "new line" : "before close"));
            assertNull(window.active().uiState().log);
            assertEquals(removed, window.active().state().isDirty());
            assertEquals(removed, window.active().state().getCurrentResource() == null);
            assertFalse(screen(window).contains("original"));

            var target = directory.resolve("copy.md");
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            pump(window, () -> window.selected().uiState().modalState.isSaveAs());
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.event(new TextInput(target.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> !window.documentIo.busy() && Files.exists(target));
            assertEquals(removed ? "# current\r\nnew line" : "# current\r\nnew line\nbefore close", Files.readString(target));
            assertEquals(!removed, Files.exists(window.document));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptedSourceCloseKeepsTheReaderAndCanBeRetried(boolean duringComparison) throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.ui.autoReloadUnmodifiedFilesSetting = false;
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var owner = UiRecipient.presentation(window.selected(), UiRecipient.Flow.LOCAL);
            if (duringComparison) append(window.document, "before close");
            var close = CommandInvocation.of(TuinkCommand.TAB_CLOSE.id());
            window.controller.invokeCommand(close, owner);
            assertTrue(log.exiting());
            if (duringComparison) {
                // The verified base is available one owner turn before the comparison can be collected.
                pump(window, () -> log.lastCompleteDraft() != null && log.lastCompleteDraft().lines().size() == 2);
                assertTrue(log.exiting());
                window.controller.handlePoll(new TuiEventLoop.Poll<>(KeyStroke.of(KeyStroke.Key.ARROW_UP), false, false));
            } else window.controller.invokeCommand(close, owner);
            pump(window, () -> !log.exiting());
            assertSame(log, owner.state().log);
            assertEquals(2, window.context.presentations().size());
            assertEquals(1, window.active().tabSession().model().lineCount());
            append(window.document, "still following");
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("still following"));
            // Up pins the visible text as usual, while the reader continues polling.
            if (duringComparison) window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            pump(window, () -> screen(window).contains("still following"));
            window.command(TuinkCommand.TAB_CLOSE);
            pump(window, () -> window.context.presentations().size() == 1 && window.selected() instanceof PreviewTab
                && screen(window).contains("still following"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptedCloseOnlyRetiresThePageIfVerificationReplacedItsPrefix(boolean rewrite) throws Exception {
        String header = "x".repeat(90);
        var lines = List.of(header, "ORIGINAL", "y".repeat(90));
        try (var window = new EditorWindowFixture(directory, "document.md", false, lines)) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "0");
            pump(window, log.browser::browsing);
            if (rewrite) {
                try (var file = java.nio.channels.FileChannel.open(window.document, StandardOpenOption.WRITE)) {
                    file.write(java.nio.ByteBuffer.wrap("REPAIRED".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        header.length() + 1);
                }
            }
            append(window.document, "ADDED");
            var owner = UiRecipient.presentation(window.selected(), UiRecipient.Flow.LOCAL);
            window.controller.invokeCommand(CommandInvocation.of(TuinkCommand.TAB_CLOSE.id()), owner);
            window.controller.invokeCommand(CommandInvocation.of(TuinkCommand.TAB_NEW.id()), owner);
            pump(window, () -> !log.exiting() && log.view.latest().lines().contains("ADDED"));
            assertSame(log, owner.state().log);
            assertNull(log.failure());
            assertEquals(rewrite ? TabContent.Window.PREVIOUS : TabContent.Window.CURRENT, log.searchContent().window());
        }
    }

    @Test void closingLogSourceCannotRetireAnotherViewAfterASwitch() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var source = window.active().uiState();
            var owner = UiRecipient.presentation(window.selected(), UiRecipient.Flow.LOCAL);
            window.controller.invokeCommand(CommandInvocation.of(TuinkCommand.TAB_CLOSE.id()), owner);
            assertTrue(log.exiting());
            window.controller.invokeCommand(CommandInvocation.of(TuinkCommand.TAB_NEW.id()), owner);
            pump(window, () -> !log.exiting());
            assertSame(log, source.log);
            assertEquals(3, window.context.presentations().size());
            window.event(new TextInput("other draft"));
            assertEquals("other draft", window.active().tabSession().model().getLine(0));
        }
    }

    @Test void unavailableLogCannotBeRecreatedFromAStalePreview() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            var source = window.active().uiState();
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            window.command(TuinkCommand.TAB_NEXT);
            var moved = Files.move(window.document, directory.resolve("moved.md"));
            window.command(TuinkCommand.DOCUMENT_SAVE);
            pump(window, () -> !log.exiting() && screen(window).contains("Cannot save the log"));
            assertSame(log, source.log);
            assertTrue(window.selected().uiState().modalState.isNone());
            assertFalse(Files.exists(window.document));
            assertEquals("# original", Files.readString(moved));
        }
    }

    @Test void delayedPreviewSaveCannotOpenADialogInAnotherTab() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            var source = window.active().uiState();
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            append(window.document, "last line");
            window.command(TuinkCommand.TAB_NEXT);
            var preview = UiRecipient.presentation(window.selected(), UiRecipient.Flow.LOCAL);
            // Both inputs reach the owner before it can collect the worker's result.
            window.controller.invokeCommand(CommandInvocation.of(TuinkCommand.DOCUMENT_SAVE_AS.id()), preview);
            assertTrue(log.exiting());
            window.controller.invokeCommand(CommandInvocation.of(TuinkCommand.TAB_NEW.id()), preview);
            pump(window, () -> !log.exiting());
            assertSame(log, source.log);
            assertTrue(preview.state().modalState.isNone());
            assertTrue(window.selected().uiState().modalState.isNone());
            window.event(new TextInput("other draft"));
            assertEquals("other draft", window.active().tabSession().model().getLine(0));
            assertEquals("# original\nlast line", Files.readString(window.document));
        }
    }

    private LogModeController openOversizeLog(EditorWindowFixture window) throws Exception {
        window.ui.logAutoThresholdMiBSetting = 100;
        var path = oversizeFile("first.log", "FIRST-TAIL");
        window.controller.openInitialPath(path, new PreparedDocumentOpen(JvmDocumentStorage.resource(path),
            DocumentOpenMode.UTF_8, false, ResourceMode.MEMORY, 0, true));
        pump(window, () -> window.selected().uiState().log != null && window.selected().uiState().log.sizeLimited());
        return window.selected().uiState().log;
    }

    private static void openLastFile(EditorWindowFixture window, Path file) throws Exception {
        window.command(TuinkCommand.DOCUMENT_OPEN);
        if (!window.tree.root().equals(file.getParent())) window.tree.setRoot(file.getParent());
        window.await(() -> !window.tree.loading());
        window.event(KeyStroke.of(KeyStroke.Key.END));
        assertEquals(file, window.tree.state().selectedId().path());
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> !window.documentIo.busy());
    }

    @ParameterizedTest
    @EnumSource(value = KeyStroke.Key.class, names = {"L", "T"})
    void cancellingBytePromptsPreservesBothFollowingAndManualPause(KeyStroke.Key key) throws Exception {
        try (var window = new EditorWindowFixture(directory, false, lines(80))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var open = KeyStroke.of(key, KeyStroke.Modifier.CTRL);
            var escape = KeyStroke.of(KeyStroke.Key.ESCAPE);
            window.event(open);
            window.event(new TextInput("50"));
            assertTrue(log.browser.prompting());
            append(window.document, "WHILE-OPEN");
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("WHILE-OPEN"));
            window.event(escape);
            assertFalse(log.browser.promptingOrReading());
            assertTrue(log.view.following());
            assertTrue(log.ranges.following());
            pump(window, () -> screen(window).contains("WHILE-OPEN"));

            window.command(TuinkCommand.CURSOR_PAGE_UP);
            var pinned = log.view.snapshot();
            int first = log.ranges.first();
            window.event(open);
            window.event(escape);
            append(window.document, "STILL-PAUSED");
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("STILL-PAUSED"));
            assertFalse(log.view.following());
            assertFalse(log.ranges.following());
            assertSame(pinned, log.view.snapshot());
            assertEquals(first, log.ranges.first());
            assertFalse(screen(window).contains("STILL-PAUSED"));
        }
    }

    @Test void byteSearchOnlyPausesWhenAPageIsOpened() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, lines(80))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.T, "ABSENT");
            pump(window, () -> screen(window).contains("совпадений нет"));
            assertTrue(log.ranges.following());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(log.view.following());
            submit(window, KeyStroke.Key.T, "ROW0001");
            pump(window, log.browser::browsing);
            assertFalse(log.view.following());
            assertFalse(log.ranges.following());
            assertTrue(screen(window).contains("ROW0001"));
        }
    }

    @Test void navigateSearchAndReturnToLiveTailWithoutAnEditableSnapshot() throws Exception {
        Path path = directory.resolve("navigation.log");
        long middle = 50L << 30;
        try (var out = new java.io.RandomAccessFile(path.toFile(), "rw")) {
            out.writeBytes("START\n" + "head\n".repeat(15000));
            out.seek(middle - 60000);
            out.writeBytes("line\n".repeat(12000) + "MIDDLE\n" + "line\n".repeat(23000)
                + "FOUND-ONE\n" + "line\n".repeat(12000) + "FOUND-TWO\n");
            out.seek(middle * 2 - 5);
            out.writeBytes("\nEND\n");
        }
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.controller.openInitialPath(path, new PreparedDocumentOpen(JvmDocumentStorage.resource(path),
                DocumentOpenMode.UTF_8, false, ResourceMode.MEMORY, 0, true));
            pump(window, () -> window.selected().uiState().log != null && window.selected().uiState().log.sizeLimited());
            var log = window.selected().uiState().log;
            var jump = KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL);
            var find = KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL);
            window.event(jump);
            window.event(new TextInput("150%"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertTrue(log.browser.prompting());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(log.view.following());
            assertTrue(log.ranges.following());
            window.event(jump);
            window.event(new TextInput("50%"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> screen(window).contains("MIDDLE"));
            assertFalse(log.view.following());
            assertFalse(log.ranges.following());
            assertTrue(screen(window).contains(Long.toString(middle)));
            window.event(find);
            window.event(new TextInput("FOUND-"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> screen(window).contains("FOUND-ONE"));
            window.event(find);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> screen(window).contains("FOUND-TWO"));
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            pump(window, () -> screen(window).contains("START"));
            window.event(find);
            window.event(new TextInput("ABSENT"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertTrue(log.browser.reading());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(log.browser.reading());
            append(path, "NEWEST");
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("NEWEST"));
            assertTrue(screen(window).contains("START"));
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            pump(window, () -> screen(window).contains("NEWEST") && log.ranges.following());
            assertFalse(log.browser.browsing());
            submit(window, KeyStroke.Key.T, "ABSENT");
            assertTrue(log.browser.reading());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(log.browser.reading());
            append(path, "STILL-FOLLOWING");
            log.refreshNow();
            pump(window, () -> screen(window).contains("STILL-FOLLOWING"));
            assertFalse(log.baseReady());
            assertFalse(window.active().state().isDirty());
        }
    }

    @Test void byteSeekSurvivesViewportClampingAndOnlyFindsLaterMatches() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("BEGIN", "UNIQUE", "MIDDLE", "LAST", ""))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            for (String target : List.of("20", "100%")) {
                var offset = target.equals("20") ? "20" : "25";
                submit(window, KeyStroke.Key.L, target);
                pump(window, () -> log.browser.browsing() && !log.browser.reading());
                assertTrue(screen(window).contains("байт " + offset + " / 25"), () -> screen(window));
                window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
                assertTrue(screen(window).contains("с байта " + offset), () -> screen(window));
                window.event(new TextInput("UNIQUE"));
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
                pump(window, () -> screen(window).contains("совпадений нет"));
            }
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            pump(window, () -> !log.browser.reading());
            submit(window, KeyStroke.Key.T, "UNIQUE");
            pump(window, () -> screen(window).contains("байт 6 / 25"));
            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("с байта 7"));
        }
    }

    @Test void shiftAfterAByteJumpSelectsAtTheExactColumnEvenAfterResizingNearEof() throws Exception {
        var lines = new java.util.ArrayList<>(lines(55));
        String prefix = String.join("\n", lines) + "\nbefore ";
        lines.add("before 😀 after");
        lines.add("LAST");
        try (var window = new EditorWindowFixture(directory, false, lines)) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, Integer.toString(prefix.length() + 1));
            pump(window, () -> log.browser.browsing() && !log.browser.reading());
            window.resize(31, 120);
            window.command(TuinkCommand.CURSOR_SELECT_RIGHT);
            window.command(TuinkCommand.EDIT_COPY);
            pump(window, () -> !window.host.clipboard.text().isEmpty());
            assertEquals("😀", window.host.clipboard.text());
        }
    }

    @Test void collapsingAByteSearchSelectionClearsItsHighlightButKeepsTheNextMatch() throws Exception {
        String line = "before MATCH after MATCH";
        try (var window = new EditorWindowFixture(directory, false, List.of(line))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.T, "MATCH");
            pump(window, () -> log.browser.browsing() && !log.browser.reading());
            int row = rowContaining(window, line);
            int first = window.screenRow(row).indexOf("MATCH");
            var body = window.screenStyle(row, first - 1);
            var hit = window.screenStyle(row, first);
            assertNotEquals(body, hit);

            window.command(TuinkCommand.CURSOR_SELECT_LEFT);
            assertEquals(body, window.screenStyle(row, first + 4));
            assertNotEquals(body, window.screenStyle(row, first));
            for (int i = 0; i < 4; i++) window.command(TuinkCommand.CURSOR_SELECT_LEFT);
            assertNull(log.activeRanges().selection());
            assertEquals(body, window.screenStyle(row, first));

            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> screen(window).contains("байт " + line.lastIndexOf("MATCH") + " /"));
            assertEquals(hit, window.screenStyle(row, window.screenRow(row).lastIndexOf("MATCH")));
        }
    }

    @Test void shiftExtendsTheByteSearchHitAndSubsequentMovesKeepItsAnchor() throws Exception {
        var lines = new java.util.ArrayList<>(lines(55));
        lines.add("before MATCH after");
        lines.add("LAST");
        try (var window = new EditorWindowFixture(directory, false, lines)) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.T, "MATCH");
            pump(window, () -> log.browser.browsing() && !log.browser.reading());
            window.command(TuinkCommand.EDIT_COPY);
            pump(window, () -> !window.host.clipboard.text().isEmpty());
            assertEquals("MATCH", window.host.clipboard.text());
            window.command(TuinkCommand.CURSOR_SELECT_END);
            window.command(TuinkCommand.EDIT_COPY);
            pump(window, () -> !window.host.clipboard.text().equals("MATCH"));
            assertEquals("MATCH after", window.host.clipboard.text());
            window.command(TuinkCommand.CURSOR_SELECT_LEFT);
            window.command(TuinkCommand.EDIT_COPY);
            pump(window, () -> !window.host.clipboard.text().equals("MATCH after"));
            assertEquals("MATCH afte", window.host.clipboard.text());
        }
    }

    @Test void navigationWithoutVerticalMovementKeepsTheExactSeekPosition() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("BEGIN", "UNIQUE", "MIDDLE", "LAST", ""))) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "20");
            pump(window, () -> screen(window).contains("байт 20 / 25"));
            for (var command : List.of(TuinkCommand.CURSOR_DOWN, TuinkCommand.CURSOR_PAGE_DOWN,
                    TuinkCommand.CURSOR_UP, TuinkCommand.CURSOR_PAGE_UP, TuinkCommand.CURSOR_LEFT,
                    TuinkCommand.CURSOR_RIGHT, TuinkCommand.CURSOR_HOME)) {
                window.command(command);
                assertTrue(screen(window).contains("байт 20 / 25"), () -> command + "\n" + screen(window));
            }
            window.wheel(PointerEvent.Kind.SCROLL_DOWN, 2);
            window.wheel(PointerEvent.Kind.SCROLL_UP, 2);
            assertFalse(screen(window).contains("история снимка"), () -> screen(window));
            assertTrue(log.browser.browsing());
            submit(window, KeyStroke.Key.T, "UNIQUE");
            pump(window, () -> !log.browser.reading());
            assertTrue(screen(window).contains("совпадений нет"), () -> screen(window));
        }
    }

    @Test void repeatSearchAfterHittingTheEdgeContinuesPastThePreviousMatch() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("MARKER1", "BEGIN", "MARKER2", ""))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.T, "MARKER");
            pump(window, () -> screen(window).contains("байт 0 / 22"));
            window.command(TuinkCommand.CURSOR_LEFT);
            window.command(TuinkCommand.CURSOR_PAGE_DOWN);
            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("с байта 1 "), () -> screen(window));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> !log.browser.reading());
            assertTrue(screen(window).contains("байт 14 / 22"), () -> screen(window));
        }
    }

    @ParameterizedTest
    @EnumSource(value = DocumentEncoding.class, names = {"UTF8", "UTF8_BOM", "UTF16LE_BOM", "UTF16BE_BOM"})
    void scrollingPastTheFirstTextBytePreservesTheNextSearchPosition(DocumentEncoding format) throws Exception {
        try (var window = new EditorWindowFixture(directory, "0.txt", false, List.of("plain"))) {
            var log = openEncodedLog(window, format, "FIRST ABCD\nSECOND ABCD\nLAST\n");
            int first = format.bomKind().byteLength() + "FIRST ".getBytes(format.charset()).length;
            int second = format.bomKind().byteLength() + "FIRST ABCD\nSECOND ".getBytes(format.charset()).length;
            submit(window, KeyStroke.Key.T, "ABCD");
            pump(window, () -> log.browser.browsing());
            assertTrue(screen(window).contains("байт " + first + " /"), () -> screen(window));
            for (var command : List.of(TuinkCommand.CURSOR_UP, TuinkCommand.CURSOR_PAGE_UP)) {
                window.command(command);
                pump(window, () -> !log.browser.reading());
                assertTrue(screen(window).contains("байт " + first + " /"), () -> command + "\n" + screen(window));
            }
            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("с байта " + (first + 1) + " "), () -> screen(window));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            pump(window, () -> !log.browser.reading());
            assertTrue(screen(window).contains("байт " + second + " /"), () -> screen(window));
        }
    }

    @Test void repeatSearchFindsOverlappingUtf8MatchesAfterResizeAndBackgroundAppend() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("яяя"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var find = KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL);
            var enter = KeyStroke.of(KeyStroke.Key.ENTER);
            submit(window, KeyStroke.Key.T, "яя");
            pump(window, () -> screen(window).contains("байт 0 / 6"));
            window.resize(12, 72);
            window.command(TuinkCommand.CURSOR_RIGHT);
            window.command(TuinkCommand.CURSOR_PAGE_DOWN);
            window.event(find);
            window.event(enter);
            pump(window, () -> screen(window).contains("байт 2 / 6"));
            window.event(find);
            window.event(enter);
            pump(window, () -> screen(window).contains("совпадений нет"));

            window.command(TuinkCommand.TAB_NEW);
            Files.writeString(window.document, "я", StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> log.view.latest().endByteOffset() == 8);
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.resize(24, 120);
            window.event(find);
            window.event(enter);
            pump(window, () -> screen(window).contains("байт 4 / 8"));
        }
    }

    @Test void manualScrollingReplacesTheByteTargetWithTheVisibleRow() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, lines(90))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "17");
            pump(window, () -> screen(window).contains("байт 17 /"));
            window.command(TuinkCommand.CURSOR_DOWN);
            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("с байта 28 "), () -> screen(window));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.wheel(PointerEvent.Kind.SCROLL_DOWN, 1);
            window.event(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("с байта 70 "), () -> screen(window));
            assertFalse(log.browser.reading());
        }
    }

    @Test void rewritingACharacterAsALineBreakKeepsSubsequentAppendsAndHistoryConsistent() throws Exception {
        String suffix = "z".repeat(32);
        try (var window = new EditorWindowFixture(directory, false, List.of("HEAD", "XЖ" + suffix))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            try (var file = java.nio.channels.FileChannel.open(window.document, StandardOpenOption.WRITE)) {
                file.write(java.nio.ByteBuffer.wrap(new byte[] {'\n', 'a'}), 6);
            }
            Files.writeString(window.document, "1", StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> screen(window).contains("a" + suffix + "1"));
            Files.writeString(window.document, "2\n", StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> screen(window).contains("a" + suffix + "12") && !log.previewBehind());
            assertEquals(List.of("HEAD", "X", "a" + suffix + "12", ""), log.view.latest().lines());
            assertEquals(log.view.latest().lines(), log.lastCompleteDraft().lines());
            assertTrue(log.ranges.following());
        }
    }

    @Test void aHistoryRewriteRetiresThePausedPageAndRefreshesLocalSearchMarkers() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, List.of("OLDER-LOG", "z".repeat(32)))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "0");
            pump(window, log.browser::browsing);
            try (var file = java.nio.channels.FileChannel.open(window.document, StandardOpenOption.WRITE)) {
                file.write(java.nio.ByteBuffer.wrap("NEWER-LOG".getBytes(java.nio.charset.StandardCharsets.UTF_8)), 0);
            }
            append(window.document, "ADDED");
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("ADDED") && !log.previewBehind());
            assertEquals(TabContent.Window.PREVIOUS, log.browser.window());
            assertTrue(screen(window).contains("OLDER-LOG"));
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            pump(window, () -> screen(window).contains("NEWER-LOG"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("NEWER-LOG"));
            pump(window, () -> screen(window).contains("[#a.log"));
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.event(new TextInput("OLDER-LOG"));
            pump(window, () -> screen(window).contains("[a.log"));
            assertFalse(screen(window).contains("[#a.log"));
        }
    }

    @Test void rotationKeepsTheOldPageAndItsOwnSizeUntilTheNextSeek() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("OLD".repeat(100)))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "50%");
            pump(window, () -> screen(window).contains("байт 150 / 300"));
            Files.move(window.document, directory.resolve("previous.log"));
            Files.writeString(window.document, "NEW");
            log.refreshNow();
            pump(window, () -> screen(window).contains("Файл изменился"));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(screen(window).contains("Файл изменился"), () -> screen(window));
            assertTrue(screen(window).contains("байт 150 / 300"), () -> screen(window));
            assertTrue(screen(window).contains("OLD"));
            submit(window, KeyStroke.Key.L, "0");
            pump(window, () -> screen(window).contains("байт 0 / 3") && screen(window).contains("NEW"));
            assertFalse(screen(window).contains("Файл изменился"));
        }
    }

    private static void submit(EditorWindowFixture window, KeyStroke.Key key, String text) {
        window.event(KeyStroke.of(key, KeyStroke.Modifier.CTRL));
        window.event(new TextInput(text));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }

    @Test void percentOffsetsAvoidOverflowAndRejectOutOfRangeValues() {
        assertEquals(Long.MAX_VALUE, LogBrowser.offset("100%", Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE / 2, LogBrowser.offset("50%", Long.MAX_VALUE));
        assertEquals(123456789012L, LogBrowser.offset("123456789012", Long.MAX_VALUE));
        for (String invalid : List.of("-1", "101%", "21", "1.5%", "9223372036854775808", "%"))
            assertThrows(NumberFormatException.class, () -> LogBrowser.offset(invalid, 20));
    }

    @Test void oversizeOpeningRecoversAfterRotationOrTruncationWithoutF5() throws Exception {
        for (boolean rotate : List.of(true, false)) {
            Path path = directory.resolve("oversize-" + rotate + ".log");
            try (var out = new java.io.RandomAccessFile(path.toFile(), "rw")) {
                out.writeBytes("first line\n".repeat(220));
                out.seek(JvmDocumentStorage.MAX_DOCUMENT_BYTES);
                out.writeBytes("\nLIVE-LINE\n");
            }
            try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
                window.controller.openInitialPath(path, new PreparedDocumentOpen(JvmDocumentStorage.resource(path),
                    DocumentOpenMode.UTF_8, false, ResourceMode.MEMORY, 0, true));
                pump(window, () -> window.selected().uiState().log != null && window.selected().uiState().log.sizeLimited());
                var log = window.selected().uiState().log;
                pump(window, () -> screen(window).contains("LIVE-LINE"));
                assertTrue(screen(window).contains("слежение"), screen(window));
                assertFalse(screen(window).contains("повтор подготовки"));
                if (rotate) Files.move(path, path.resolveSibling("old.log"));
                Files.writeString(path, "NEW-LINE\n");
                log.refreshNow();
                pump(window, () -> log.baseReady() && !log.sizeLimited() && screen(window).contains("NEW-LINE"));
                assertNull(log.failure());
                assertEquals(2, log.view.latest().generation());
            }
        }
    }

    @Test void manuallyEnablingLogDuringAnEmptyFilesPendingOpenIgnoresTheAutomaticThreshold() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.command(TuinkCommand.TAB_NEW);
            Path path = Files.createFile(directory.resolve("empty-pending.log"));
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            while (!jobs.isEmpty()) {
                Thread worker = new Thread(jobs.removeFirst(), "test-pending-log");
                worker.start(); worker.join(5000);
                assertFalse(worker.isAlive());
            }
            window.frame();
            LogModeController log = awaitLog(window);
            assertTrue(log.view.following());
            assertEquals(0, Files.size(path));
            window.event(new TextInput("BLOCKED"));
            assertFalse(window.active().state().isDirty());
            assertEquals(0, Files.size(path));
        }
    }

    @Test void anUnchangedLogRoundTripPreservesTheCleanDocumentsRedoHistory() throws Exception {
        List<String> original = List.of("base", "tail");
        try (var window = new EditorWindowFixture(directory, "redo.log", false, original)) {
            var session = window.active().documentSession();
            byte[] bytes = Files.readAllBytes(window.document);
            window.event(new TextInput("edited "));
            List<String> edited = window.active().tabSession().model().snapshotLines();
            assertEquals(List.of("edited base", "tail"), edited);
            assertTrue(window.active().state().isDirty());
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(original, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());

            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            awaitLog(window);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            pump(window, () -> window.selected().uiState().log == null);
            assertSame(session, window.active().documentSession());
            assertEquals(original, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
            window.command(TuinkCommand.EDIT_REDO);
            assertEquals(edited, window.active().tabSession().model().snapshotLines(),
                "unchanged log preparation and admission must preserve the existing Redo branch");
            assertTrue(window.active().state().isDirty());
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(original, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
            assertArrayEquals(bytes, Files.readAllBytes(window.document));
        }
    }

    private void findAcrossTabs(EditorWindowFixture window, String query) {
        window.command(TuinkCommand.SEARCH_OPEN);
        window.active().uiState().searchUi = new SearchController.SearchUiOptions(false,
            dev.tuink.editor.search.SearchOptions.MatchMode.SUBSTRING, true);
        window.event(new TextInput(query));
    }

    @ParameterizedTest
    @EnumSource(value = DocumentEncoding.class, names = {"UTF8", "UTF8_BOM", "UTF16LE_BOM", "UTF16BE_BOM"})
    void localFindMarksOnlyCurrentResidentLogMatchesWithoutChangingTheCount(DocumentEncoding format) throws Exception {
        assertLocalLogMarker(format, List.of("plain"));
    }

    @ParameterizedTest
    @ValueSource(ints = {10_000, 10_001})
    void aShortLogKeepsItsMarkerAcrossTheActiveDocumentsBackgroundSearchThreshold(int rows) throws Exception {
        assertLocalLogMarker(DocumentEncoding.UTF8_BOM, java.util.Collections.nCopies(rows, "plain"));
    }

    private void assertLocalLogMarker(DocumentEncoding format, List<String> active) throws Exception {
        try (var window = new EditorWindowFixture(directory, "0.txt", false, active)) {
            window.resize(24, 120);
            String bom = format.bomKind() == BomKind.NONE ? "" : "\ufeff";
            var path = Files.writeString(directory.resolve("a.log"), bom + "OLDKEY", format.charset());
            openLastFile(window, path);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("OLDKEY"));
            pump(window, () -> screen(window).contains("[#a.log"));
            assertTrue(screen(window).contains("Find 0"));
            var replacement = Files.writeString(directory.resolve("new.log"), bom + "NEWKEY", format.charset());
            Files.move(replacement, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.refreshNow();
            pump(window, () -> log.view.latest().lines().contains("NEWKEY"));
            pump(window, () -> screen(window).contains("[a.log"));
            assertFalse(screen(window).contains("[#a.log"));
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.event(new TextInput("NEWKEY"));
            pump(window, () -> screen(window).contains("[#a.log"));
            assertTrue(screen(window).contains("Find 0"));
            assertFalse(log.searchOpen);
            assertTrue(log.view.following());
        }
    }

    @Test void localFindOmitsUnconfirmedMarkersForAFileOutsideTheLogWindow() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, lines(16000))) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            awaitLog(window);
            submit(window, KeyStroke.Key.L, "112000");
            pump(window, () -> screen(window).contains("ROW8000"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("ROW0000"));
            pump(window, () -> screen(window).contains("Find 0"));
            assertFalse(screen(window).contains("[#a.log"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void allTabsDropsUnreadableLogMatchesUntilTheNextSuccessfulPoll(boolean missing) throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, List.of("OLDKEY"))) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "OLDKEY");
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs · fixed"));

            var moved = Files.move(window.document, directory.resolve("moved.log"));
            if (!missing) Files.write(window.document, new byte[] {(byte) 0xff, (byte) 0xfe, 65, 0});
            log.refreshNow();
            pump(window, () -> log.previewProblem() != null);
            pump(window, () -> screen(window).contains("Find 0 in 2 tabs · partial · log unavailable"));
            assertWindowCountAfterResize(window, 0, "log unavailable");
            assertFalse(screen(window).contains("[#a.log"));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> screen(window).contains("Not found in available text"));
            assertNull(window.active().uiState().log);

            Files.move(moved, window.document, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.refreshNow();
            // After a rotation the query can capture the live tail before history is prepared.
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs"));
            assertFalse(screen(window).contains("log unavailable"));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> log.searchOpen && selectedText(log).equals("OLDKEY"));
        }
    }

    @Test void aNewSearchFromAnotherTabSkipsUnreadableLogsAndKeepsOtherTabsSearchable() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, List.of("OLDKEY"))) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain OLDKEY"));
            Files.write(window.document, new byte[] {(byte) 0xff}, StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> log.previewProblem() != null);
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("OLDKEY"));
            pump(window, () -> screen(window).contains("Find 1"));
            assertFalse(screen(window).contains("[#a.log"));
            window.active().uiState().searchUi = new SearchController.SearchUiOptions(false,
                dev.tuink.editor.search.SearchOptions.MatchMode.SUBSTRING, true);
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs · partial · log unavailable"));
            assertFalse(screen(window).contains("[#a.log"));
            assertEquals("OLDKEY", log.view.latest().lines().getFirst());
        }
    }

    @Test void allTabsFindsAnAppendAndRetiresTheHitAcrossRotation() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, List.of("start"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            append(window.document, "NEEDLE");
            log.refreshNow();
            pump(window, () -> screen(window).contains("NEEDLE"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "NEEDLE");
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs"));
            var replacement = Files.writeString(directory.resolve("new.log"), "rotated");
            Files.move(replacement, window.document, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.refreshNow();
            pump(window, () -> screen(window).contains("Find 0 in 2 tabs"));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> screen(window).contains("Not found"));
            assertNull(window.active().uiState().log);
        }
    }

    @Test void allTabsRevealsTheActualLogRowAndLeavesTheEditingSelectionAlone() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, lines(100))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            assertFalse(screen(window).contains("ROW0000"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "ROW0000");
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs"));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> log.searchOpen && screen(window).contains("ROW0000|entry"));
            assertEquals("ROW0000", log.query.text());
            assertFalse(window.active().uiState().searchMode);
            assertNull(window.active().state().getSelectionAnchor());
            window.command(TuinkCommand.UI_ESCAPE);
            assertFalse(log.searchOpen);
            assertFalse(window.active().state().isDirty());
        }
    }

    private LogModeController openEncodedLog(EditorWindowFixture window, DocumentEncoding format, String text)
            throws Exception {
        window.resize(24, 120);
        String bom = format.bomKind() == BomKind.NONE ? "" : "\ufeff";
        openLastFile(window, Files.writeString(directory.resolve("a.log"), bom + text, format.charset()));
        window.command(TuinkCommand.VIEW_TOGGLE_LOG);
        var log = awaitLog(window);
        assertEquals(format.bomKind(), log.view.latest().bomKind());
        return log;
    }

    @ParameterizedTest
    @EnumSource(value = DocumentEncoding.class, names = {"UTF8", "UTF8_BOM", "UTF16LE_BOM", "UTF16BE_BOM"})
    void allTabsTreatsTheFirstByteWindowAsCompleteOnlyUntilTheLogGrows(DocumentEncoding format) throws Exception {
        try (var window = new EditorWindowFixture(directory, "0.txt", false, List.of("plain"))) {
            var log = openEncodedLog(window, format, "FIRST ABCD\nSECOND ABCD\nLAST\n");
            submit(window, KeyStroke.Key.L, "0");
            pump(window, () -> log.browser.browsing());
            window.command(TuinkCommand.TAB_PREVIOUS);
            findAcrossTabs(window, "ABCD");
            pump(window, () -> screen(window).contains("Find 2 in 2 tabs"));
            assertFalse(screen(window).contains("partial"), () -> screen(window));
            assertEquals(TabContent.Window.NONE, log.browser.window());

            Files.writeString(directory.resolve("a.log"), "ABCD\n", format.charset(), StandardOpenOption.APPEND);
            log.refreshNow();
            pump(window, () -> log.browser.window() == TabContent.Window.CURRENT);
            pump(window, () -> screen(window).contains("Find 2 in 2 tabs · partial · window"));
        }
    }

    @Test void allTabsIdentifiesTheByteWindowEvenIfTheEntireLogIsPrepared() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, lines(16000))) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "112000");
            pump(window, () -> screen(window).contains("ROW8000"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "ROW0000");
            pump(window, () -> screen(window).contains("Find 0 in 2 tabs"));
            assertTrue(screen(window).contains("partial · window"), () -> screen(window));
            assertWindowCountAfterResize(window, 0, "window");
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> screen(window).contains("Not found in available text"));
            assertTrue(log.browser.browsing());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void allTabsRelabelsThePausedWindowOnRotationAndStillNavigatesItsText(boolean unreadable) throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, lines(16000))) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.L, "112000");
            pump(window, () -> screen(window).contains("ROW8000"));
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "ROW8000");
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs"));
            var replacement = Files.writeString(directory.resolve("new.log"), "rotated");
            if (unreadable) Files.write(replacement, new byte[]{(byte) 0xff});
            Files.move(replacement, window.document, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            log.refreshNow();
            pump(window, () -> screen(window).contains("Find 1 in 2 tabs · partial · old window"));
            assertWindowCountAfterResize(window, 1, "old window");
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> log.searchOpen && screen(window).contains("ROW8000|entry"));
            assertTrue(screen(window).contains("снимок"), () -> screen(window));
        }
    }

    @Test void allTabsKeepsBothTheOldWindowAndTheUnavailableLogVisible() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.log", false, lines(16000))) {
            window.resize(24, 140);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var paused = awaitLog(window);
            submit(window, KeyStroke.Key.L, "112000");
            pump(window, () -> screen(window).contains("ROW8000"));
            var second = Files.writeString(directory.resolve("b.log"), "ROW8000");
            openLastFile(window, second);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var live = awaitLog(window);
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "ROW8000");
            pump(window, () -> screen(window).contains("Find 2 in 3 tabs"));
            Files.delete(window.document);
            Files.delete(second);
            paused.refreshNow();
            live.refreshNow();
            pump(window, () -> screen(window).contains("Find 1 in 3 tabs · partial · old window · log unavailable"));
            window.resize(24, 49);
            assertTrue(screen(window).contains("Find 1 · old window · error"), () -> screen(window));
        }
    }

    private static void assertWindowCountAfterResize(EditorWindowFixture window, int matches, String label) {
        var scope = window.active().uiState().searchPresentation.capturedScope();
        // Document widths in a 96- or 80-column terminal with the default tree and divider.
        for (int columns : new int[]{65, 49}) {
            window.resize(24, columns);
            String status = window.screenRow(window.height - 1);
            assertTrue(status.contains("Find " + matches + " · " + label), status);
            assertTrue(status.contains("INS"), status);
        }
        window.resize(24, 120);
        String status = window.screenRow(window.height - 1);
        assertTrue(status.contains("Find " + matches + " in 2 tabs · partial · " + label), status);
        assertSame(scope, window.active().uiState().searchPresentation.capturedScope());
    }

    @Test void allTabsIncludesTheAvailableTailAndMarksThePartialCount() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("start"))) {
            var log = openOversizeLog(window);
            openLastFile(window, Files.writeString(directory.resolve("z.txt"), "plain"));
            findAcrossTabs(window, "FIRST-TAIL");
            pump(window, () -> screen(window).contains("Find 1 in 3 tabs") && screen(window).contains("partial"));
            window.command(TuinkCommand.SEARCH_PREVIOUS);
            pump(window, () -> log.searchOpen && "FIRST-TAIL".equals(selectedText(log))
                && screen(window).lines().anyMatch(row -> row.contains("FIRST-TAIL") && !row.contains("Find:")));
            assertSame(log, window.active().uiState().log);
        }
    }

    @Test void repeatedLogSearchNextVisitsTheThirdMatchAndWrapsWithoutRestartingAtTheFirst() throws Exception {
        List<String> original = List.of("row0 Needle", "row1 NEEDLE", "row2 nEeDlE");
        try (var window = new EditorWindowFixture(directory, "search.log", false, original)) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            LogModeController log = awaitLog(window);
            byte[] bytes = Files.readAllBytes(window.document);
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("needle"));
            assertTrue(log.searchOpen);
            pump(window, () -> "Needle".equals(selectedText(log)));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> "NEEDLE".equals(selectedText(log)));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> "nEeDlE".equals(selectedText(log)));
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> "Needle".equals(selectedText(log)));
            window.command(TuinkCommand.SEARCH_PREVIOUS);
            pump(window, () -> "nEeDlE".equals(selectedText(log)));
            assertFalse(log.view.following());
            assertEquals(original, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
            assertArrayEquals(bytes, Files.readAllBytes(window.document));
        }
    }

    @Test void manualLogStartsAtEofBlocksWritesAndPinsTheVisibleFrameUntilCtrlEnd() throws Exception {
        List<String> original = lines(80);
        try (var window = new EditorWindowFixture(directory, "service.log", false, original)) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            LogModeController log = awaitLog(window);
            assertTrue(screen(window).contains("ROW0079|"));
            assertTrue(screen(window).contains("только чтение"));
            assertTrue(screen(window).contains("[Disable log]"));
            assertTrue(log.view.following());
            byte[] initialBytes = Files.readAllBytes(window.document);
            window.event(new TextInput("MUST NOT MODIFY LOG"));
            window.command(TuinkCommand.EDIT_PASTE);
            window.command(TuinkCommand.EDIT_CUT);
            window.command(TuinkCommand.DOCUMENT_SAVE);
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            assertTrue(window.selected().uiState().modalState.isNone());
            assertEquals(original, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
            assertArrayEquals(initialBytes, Files.readAllBytes(window.document));

            append(window.document, "APPEND-ONE");
            pump(window, () -> log.view.snapshot().lines().contains("APPEND-ONE"));
            assertTrue(screen(window).contains("APPEND-ONE"));
            window.command(TuinkCommand.CURSOR_PAGE_UP);
            assertFalse(log.view.following());
            LogFrame pinned = log.view.snapshot();
            append(window.document, "APPEND-TWO");
            pump(window, () -> log.view.latest().lines().contains("APPEND-TWO"));
            assertSame(pinned, log.view.snapshot());
            assertFalse(screen(window).contains("APPEND-TWO"));
            window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            pump(window, () -> log.view.following() && log.view.snapshot().lines().contains("APPEND-TWO"));
            assertTrue(screen(window).contains("APPEND-TWO"));
            assertEquals(original, window.active().tabSession().model().snapshotLines(),
                "tail updates must not mutate the separately prepared editing model");
        }
    }

    @Test void visibleDisableAdmitsAFreshFiniteSnapshotAndLogCanBeEnabledAgain() throws Exception {
        try (var window = new EditorWindowFixture(directory, "disable.log", false, lines(40))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            LogModeController first = awaitLog(window);
            append(window.document, "SEEN-BEFORE-DISABLE");
            pump(window, () -> first.view.snapshot().lines().contains("SEEN-BEFORE-DISABLE"));
            byte[] bytes = Files.readAllBytes(window.document);
            int row = rowContaining(window, "[Disable log]");
            int column = window.screenRow(row).indexOf("[Disable log]") + 3;
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            pump(window, () -> window.selected().uiState().log == null);
            assertTrue(window.active().tabSession().model().snapshotLines().contains("SEEN-BEFORE-DISABLE"));
            assertFalse(window.active().state().isDirty());
            assertFalse(screen(window).contains("[Disable log]"));
            assertEquals(-1, first.nanosUntilWakeup(System.nanoTime()));
            assertArrayEquals(bytes, Files.readAllBytes(window.document));

            window.event(new TextInput("EDITABLE"));
            assertTrue(String.join("\n", window.active().tabSession().model().snapshotLines()).contains("EDITABLE"));
            window.command(TuinkCommand.EDIT_UNDO);
            assertFalse(window.active().state().isDirty());
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            LogModeController again = awaitLog(window);
            assertNotSame(first, again);
            List<String> unchanged = window.active().tabSession().model().snapshotLines();
            window.event(new TextInput("BLOCKED AGAIN"));
            assertEquals(unchanged, window.active().tabSession().model().snapshotLines());
            assertTrue(screen(window).contains("только чтение"));
            assertArrayEquals(bytes, Files.readAllBytes(window.document));
        }
    }

    @Test void preparedFullHistoryHasPositiveCoordinatesAndRemainsReadOnly() throws Exception {
        List<String> original = lines(2500);
        try (var window = new EditorWindowFixture(directory, "history.log", false, original)) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            LogModeController log = awaitLog(window);
            assertEquals(2000, log.view.snapshot().lines().size());
            // A prepared disk snapshot and its detached viewport are separate
            // publications. Wait for actual text, not only baseReady bookkeeping.
            pump(window, () -> screen(window).contains("ROW2499|"));
            window.event(KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
            pump(window, () -> log.history && screen(window).contains("ROW0000|"));
            assertTrue(screen(window).contains("ROW0000|"));
            assertEquals(0, window.active().state().getCursor().line());
            assertTrue(screen(window).contains("только чтение"));
            assertTrue(screen(window).contains("[Disable log]"));
            byte[] bytes = Files.readAllBytes(window.document);
            window.event(new TextInput("HISTORY MUST STAY READONLY"));
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            assertTrue(window.selected().uiState().modalState.isNone());
            assertEquals(original, window.active().tabSession().model().snapshotLines());
            assertArrayEquals(bytes, Files.readAllBytes(window.document));
            window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            assertFalse(log.history);
            assertTrue(log.view.following());
            pump(window, () -> screen(window).contains("ROW2499|"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = KeyStroke.Key.class, names = {"END", "HOME", "ARROW_UP"})
    void navigationLeavesAnAcceptedCopyAndItsDependentPasteIntact(KeyStroke.Key key) throws Exception {
        String tail = "x".repeat(100_000) + "TAIL-😀";
        try (var window = new EditorWindowFixture(directory, "copy.log", false, List.of("start", tail))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var view = awaitLog(window).activeRanges();
            window.host.clipboard.setText("stale");
            var left = KeyStroke.of(KeyStroke.Key.ARROW_LEFT, KeyStroke.Modifier.SHIFT);
            var jump = key == KeyStroke.Key.ARROW_UP ? KeyStroke.of(key) : KeyStroke.of(key, KeyStroke.Modifier.CTRL);
            for (var event : List.of(left, KeyStroke.of(KeyStroke.Key.C, KeyStroke.Modifier.CTRL), left, jump))
                window.controller.handlePoll(new TuiEventLoop.Poll<>(event, false, false));
            assertFalse(view.selectionPending());
            assertEquals(key == KeyStroke.Key.END, view.following());
            window.command(TuinkCommand.TAB_NEW);
            window.command(TuinkCommand.EDIT_PASTE);
            pump(window, () -> !window.active().tabSession().model().snapshotLines().equals(List.of("")));
            assertEquals(List.of("😀"), window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void aNewCopyAfterNavigationSupersedesTheDetachedSelection() throws Exception {
        try (var window = new EditorWindowFixture(directory, "copy.log", false, List.of("first", "x".repeat(100_000)))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var view = awaitLog(window).activeRanges();
            var copy = KeyStroke.of(KeyStroke.Key.C, KeyStroke.Modifier.CTRL);
            for (var key : List.of(KeyStroke.of(KeyStroke.Key.ARROW_LEFT, KeyStroke.Modifier.SHIFT), copy,
                    KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL),
                    KeyStroke.of(KeyStroke.Key.ARROW_RIGHT, KeyStroke.Modifier.SHIFT), copy))
                window.controller.handlePoll(new TuiEventLoop.Poll<>(key, false, false));
            pump(window, () -> !view.busy() && !window.host.clipboard.text().isEmpty());
            assertEquals("f", window.host.clipboard.text());
        }
    }

    @Test void copyOutlivesTheSearchPageClosedByFollow() throws Exception {
        String line = "MARK" + "x".repeat(12_000) + "END";
        try (var window = new EditorWindowFixture(directory, "copy.log", false, List.of(line, "last"))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.T, "MARK");
            pump(window, () -> log.browser.browsing() && !log.browser.reading() && !log.activeRanges().busy());
            window.host.clipboard.setText("stale");
            for (var key : List.of(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.SHIFT),
                    KeyStroke.of(KeyStroke.Key.ARROW_LEFT, KeyStroke.Modifier.SHIFT),
                    KeyStroke.of(KeyStroke.Key.C, KeyStroke.Modifier.CTRL)))
                window.controller.handlePoll(new TuiEventLoop.Poll<>(key, false, false));
            assertTrue(log.activeRanges().selectionPending());
            window.controller.handlePoll(new TuiEventLoop.Poll<>(
                KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL), false, false));
            assertFalse(log.browser.browsing());
            assertTrue(log.activeRanges().following());
            pump(window, () -> !window.host.clipboard.text().equals("stale"));
            assertEquals(line.substring(0, line.length() - 1), window.host.clipboard.text());
        }
    }

    @Test void copyCapturesOnlyEarlierShiftMovesEvenWhenTheLogTabIsLeftBeforeTheNextFrame() throws Exception {
        String tail = "x".repeat(100_000) + "TAIL-END";
        try (var window = new EditorWindowFixture(directory, "selection.log", false, List.of("start", tail))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var view = awaitLog(window).activeRanges();
            window.host.clipboard.setText("stale");
            var left = KeyStroke.of(KeyStroke.Key.ARROW_LEFT, KeyStroke.Modifier.SHIFT);
            for (int i = 0; i < 4; i++) window.controller.handlePoll(new TuiEventLoop.Poll<>(left, false, false));
            assertNull(view.selection());
            window.controller.handlePoll(new TuiEventLoop.Poll<>(
                KeyStroke.of(KeyStroke.Key.C, KeyStroke.Modifier.CTRL), false, false));
            window.controller.handlePoll(new TuiEventLoop.Poll<>(left, false, false));
            window.command(TuinkCommand.TAB_NEW);
            window.command(TuinkCommand.EDIT_PASTE);
            pump(window, () -> !window.active().tabSession().model().snapshotLines().equals(List.of("")));
            assertEquals(List.of("-END"), window.active().tabSession().model().snapshotLines());
            assertEquals(tail.length() - 5, view.selection().firstOffset());
        }
    }

    @Test void backgroundLogKeepsFollowingWhileAnotherTabEditsAndClosingItPreservesThatTab() throws Exception {
        try (var window = new EditorWindowFixture(directory, "background.log", false, lines(60))) {
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            LogModeController log = awaitLog(window);
            var logSession = window.active().documentSession();
            window.command(TuinkCommand.TAB_NEW);
            var ordinarySession = window.active().documentSession();
            assertNotSame(logSession, ordinarySession);
            assertNull(window.selected().uiState().log);
            window.event(new TextInput("independent ordinary tab"));
            assertEquals(List.of("independent ordinary tab"), window.active().tabSession().model().snapshotLines());
            append(window.document, "BACKGROUND-APPEND");
            pump(window, () -> log.view.latest().lines().contains("BACKGROUND-APPEND"));
            assertSame(ordinarySession, window.active().documentSession());
            assertEquals(List.of("independent ordinary tab"), window.active().tabSession().model().snapshotLines());
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(logSession, window.active().documentSession());
            pump(window, () -> screen(window).contains("BACKGROUND-APPEND"));
            window.command(TuinkCommand.TAB_CLOSE);
            assertEquals(1, window.tabs.size());
            assertSame(ordinarySession, window.active().documentSession());
            assertEquals(-1, log.nanosUntilWakeup(System.nanoTime()));
            window.event(new TextInput(" still editable"));
            assertEquals(List.of("independent ordinary tab still editable"), window.active().tabSession().model().snapshotLines());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancelBeforePreviewDiscardsOnlyTheNewRequestFromALog(boolean click) throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            var request = startPendingOpen(window);
            if (click) {
                window.frame();
                int row = rowContaining(window, "[Cancel]");
                window.pointer(PointerEvent.Kind.PRESS, row, window.screenRow(row).indexOf("[Cancel]") + 2);
            } else window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(request.operation().cancelled());
            assertFalse(window.documentIo.busy());
            jobs.removeFirst().run();
            append(window.document, "still following");
            log.refreshNow();
            pump(window, () -> screen(window).contains("still following"));
            assertSame(log, window.active().uiState().log);
            assertEquals(1, window.tabs.size());
        }
    }

    private FilePickerOpenWorkflow.OpenRequest startPendingOpen(EditorWindowFixture window) throws Exception {
        Files.writeString(directory.resolve("z-next.txt"), "never publish");
        window.command(TuinkCommand.DOCUMENT_OPEN);
        window.await(() -> !window.tree.loading());
        window.event(KeyStroke.of(KeyStroke.Key.END));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        var request = window.selected().uiState().pendingOpen;
        assertNotNull(request);
        assertNull(request.operation().preview());
        return request;
    }

    @Test void completedLogSearchDoesNotConsumeEscapeDuringTheNextOpen() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.resize(24, 120);
            window.command(TuinkCommand.VIEW_TOGGLE_LOG);
            var log = awaitLog(window);
            submit(window, KeyStroke.Key.T, "absent");
            pump(window, () -> screen(window).contains("совпадений нет"));
            var request = startPendingOpen(window);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(request.operation().cancelled());
            jobs.removeFirst().run();
            window.frame();
            assertEquals(1, window.tabs.size());
            assertSame(log, window.active().uiState().log);
            assertTrue(screen(window).contains("original"));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(screen(window).contains("совпадений нет"));
        }
    }

    @Test void escapeClosesLogSearchBeforeCancellingTheOpeningReader() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var automatic = new AutomaticOpen(directory.resolve("cancel.log"))) {
            var original = window.active();
            window.controller.openInitialPath(automatic.path, automatic.prepared);
            automatic.start(jobs.removeFirst());
            assertTrue(automatic.freezeEntered.await(5, TimeUnit.SECONDS));
            pump(window, () -> window.selected().uiState().log != null);
            var log = window.selected().uiState().log;
            window.event(KeyStroke.of(KeyStroke.Key.F, KeyStroke.Modifier.CTRL));
            assertTrue(log.searchOpen);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(log.searchOpen);
            assertFalse(automatic.prepared.cancelled());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(automatic.prepared.cancelled());
            automatic.finish();
            pump(window, () -> automatic.closedReaders.get() == 1);
            assertSame(original, window.active());
            assertEquals(1, window.tabs.size());
            assertEquals("original", original.tabSession().model().getLine(0));
        }
    }

    @Test void automaticLogAppearsBeforeFullPreparationOnTheFirstFrameAndClosesItsClaimedLeaseOnAWorker() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add, false);
             var automatic = new AutomaticOpen(directory.resolve("automatic.log"))) {
            var originalSession = window.active().documentSession();
            window.controller.openInitialPath(automatic.path, automatic.prepared);
            assertEquals(1, jobs.size());
            automatic.start(jobs.removeFirst());
            assertTrue(automatic.freezeEntered.await(5, TimeUnit.SECONDS));
            assertDoesNotThrow(window::frame, "automatic log progress must work before initial geometry");
            pump(window, () -> window.selected().uiState().log != null);
            LogModeController log = window.selected().uiState().log;
            assertTrue(screen(window).contains("ROW0079|"));
            assertTrue(screen(window).contains("только чтение"));
            assertFalse(automatic.finished());
            assertEquals(2, window.tabs.size());
            assertEquals(List.of(""), window.active().tabSession().model().snapshotLines());
            assertEquals(100L * 1024 * 1024 + 1, automatic.syntheticSize);
            assertTrue(Files.size(automatic.path) < 4096, "the threshold test must not allocate a large corpus");
            automatic.finish();
            pump(window, () -> !window.documentIo.busy() && log.baseReady());
            assertSame(log, window.selected().uiState().log);
            assertEquals(lines(80), window.active().tabSession().model().snapshotLines());
            assertEquals(automatic.path, JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()));
            window.event(KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
            assertDoesNotThrow(window::frame, "early auto-log history must bind its own viewport and navigation");
            assertTrue(log.history);
            assertTrue(screen(window).contains("ROW0000|"));
            assertEquals(0, window.active().state().getCursor().line());
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.command(TuinkCommand.TAB_NEXT);
            window.command(TuinkCommand.CURSOR_DOWN);
            assertEquals(1, log.ranges.first(), "history navigation belongs to the log tab");
            assertEquals(0, originalSession.view().state().getCursor().line());
            window.command(TuinkCommand.TAB_CLOSE);
            pump(window, () -> automatic.closedReaders.get() == 1);
            assertEquals(1, window.tabs.size());
            assertSame(originalSession, window.active().documentSession());
            assertEquals(0, automatic.writes.get());
        }
    }

    private static String selectedText(LogModeController log) {
        var hit = log.search.selected();
        var scope = log.search.scope();
        if (hit == null || scope == null) return "";
        var source = hit.tail() ? scope.tail : scope.prefix;
        return source.lineText(hit.line()).subSequence(hit.start(), hit.end()).toString();
    }

    private static LogModeController awaitLog(EditorWindowFixture window) {
        pump(window, () -> window.selected().uiState().log != null
            && window.selected().uiState().log.view.snapshot() != null && window.selected().uiState().log.baseReady());
        return window.selected().uiState().log;
    }

    private static void pump(EditorWindowFixture window, BooleanSupplier ready) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            window.frame();
            if (ready.getAsBoolean()) return;
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        } while (System.nanoTime() < deadline);
        fail("Log window did not reach its expected state:\n" + screen(window));
    }

    private static List<String> lines(int count) {
        return IntStream.range(0, count).mapToObj(index -> "ROW%04d|entry".formatted(index)).toList();
    }
    private static void append(Path path, String line) throws IOException {
        Files.writeString(path, "\n" + line, StandardOpenOption.APPEND);
    }
    private static String screen(EditorWindowFixture window) {
        return IntStream.range(0, window.height).mapToObj(window::screenRow).collect(Collectors.joining("\n"));
    }
    private static int rowContaining(EditorWindowFixture window, String token) {
        for (int row = 0; row < window.height; row++) if (window.screenRow(row).contains(token)) return row;
        throw new AssertionError("No visible " + token + " in\n" + screen(window));
    }

    /** Synthetic size selects auto-log; all real text and capture bytes remain tiny and file-backed. */
    private static final class AutomaticOpen implements AutoCloseable {
        final Path path;
        final long syntheticSize = 100L * 1024 * 1024 + 1;
        final CountDownLatch freezeEntered = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger closedReaders = new AtomicInteger(), writes = new AtomicInteger();
        final PreparedDocumentOpen prepared;
        private Thread worker;

        AutomaticOpen(Path path) throws IOException {
            this.path = path.toAbsolutePath().normalize();
            Files.writeString(this.path, String.join("\n", lines(80)));
            DocumentResource physical = JvmDocumentStorage.resource(this.path);
            Thread owner = Thread.currentThread();
            class Storage implements DocumentStorage, LogDocumentStorage {
                private void workerOnly() { assertNotSame(owner, Thread.currentThread(), "log provider I/O belongs to a worker"); }
                @Override public long size(DocumentResource resource, StorageOperation operation) throws IOException {
                    workerOnly(); operation.checkCancelled(); return syntheticSize;
                }
                @Override public LogTailReader openLog(DocumentResource resource, LogReadOptions options, StorageOperation operation)
                    throws IOException {
                    workerOnly();
                    assertEquals(DocumentOpenMode.DETECT, options.openMode());
                    LogTailReader live = ((LogDocumentStorage) physical.storage()).openLog(physical, options, operation);
                    return new LogTailReader() {
                        @Override public DocumentResource resource() { return physical; }
                        @Override public LogReadOptions options() { return options; }
                        @Override public LogFrame poll(StorageOperation operation) throws IOException {
                            workerOnly(); return live.poll(operation);
                        }
                        @Override public FrozenLogSnapshot freeze(StorageOperation operation) throws IOException {
                            workerOnly(); freezeEntered.countDown();
                            try {
                                if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Initial capture was not released");
                            } catch (InterruptedException interruption) {
                                Thread.currentThread().interrupt(); throw new IOException(interruption);
                            }
                            operation.checkCancelled();
                            return live.freeze(operation);
                        }
                        @Override public void close() throws IOException {
                            workerOnly(); live.close(); closedReaders.incrementAndGet();
                        }
                    };
                }
                @Override public DocumentLoad load(DocumentResource resource, DocumentOpenMode mode, boolean missing) {
                    throw new AssertionError("Automatic log must prepare its finite capture");
                }
                @Override public SaveTarget inspect(DocumentResource resource, ResourceBinding current) { throw new AssertionError("Log cannot save"); }
                @Override public boolean isCurrentTarget(DocumentResource resource, ResourceBinding current) { throw new AssertionError("Log cannot save"); }
                @Override public SavedDocument write(DocumentSave request, SaveAuthorization authorization) {
                    writes.incrementAndGet(); throw new AssertionError("Log cannot save");
                }
            }
            var storage = new Storage();
            DocumentResource input = new DocumentResource() {
                @Override public ResourceId id() { return physical.id(); }
                @Override public String displayName() { return physical.displayName(); }
                @Override public String nameHint() { return physical.nameHint(); }
                @Override public DocumentStorage storage() { return storage; }
            };
            prepared = new PreparedDocumentOpen(input, DocumentOpenMode.DETECT, false, ResourceMode.MEMORY,
                100L * 1024 * 1024);
        }
        void start(Runnable read) { worker = new Thread(read, "automatic-log-test-read"); worker.start(); }
        boolean finished() { return worker == null || !worker.isAlive(); }
        void finish() throws InterruptedException {
            release.countDown(); worker.join(5000); assertFalse(worker.isAlive(), "finite log capture must finish");
        }
        @Override public void close() throws InterruptedException { if (worker != null) finish(); }
    }
}
