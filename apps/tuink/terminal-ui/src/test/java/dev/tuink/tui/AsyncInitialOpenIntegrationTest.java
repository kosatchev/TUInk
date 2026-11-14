package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.TextInput;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AsyncInitialOpenIntegrationTest {
    @TempDir Path directory;

    @Test void queuedInitialOpenCanPrepareProgressBeforeTheFirstWindowGeometryAndThenPublishNormally() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add, false)) {
            Path path = Files.writeString(directory.resolve("bootstrap.txt"), "bootstrap loaded\nlast line");
            var original = window.active().tabSession();
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            assertTrue(window.documentIo.busy());
            assertDoesNotThrow(window.controller::prepareTurn,
                "Progress can be collected before rows/columns have been prepared by the first frame");
            assertDoesNotThrow(window::frame);
            assertEquals(List.of("original"), original.model().snapshotLines());
            assertEquals(1, window.tabs.size());
            runWorker(jobs);
            assertEquals(1, window.tabs.size(), "The worker cannot publish into the window");
            assertDoesNotThrow(window::frame);
            assertFalse(window.documentIo.busy());
            assertEquals(2, window.tabs.size());
            assertEquals(path, JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()));
            assertEquals(List.of("bootstrap loaded", "last line"), window.active().tabSession().model().snapshotLines());
            assertEquals(List.of("original"), original.model().snapshotLines());
        }
    }

    @Test void ambiguousInitialReadKeepsTheExplicitEncodingHint() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            Path path = Files.write(directory.resolve("ambiguous.txt"),
                new byte[] {(byte) 0xff, (byte) 0xfe, 0, 0, 65, 0, 0, 0});
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            runWorker(jobs); window.frame();
            assertTrue(window.notification.message.contains("--open-as-utf16le"));
            assertEquals(List.of("original"), window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void initialOpenRendersLoadingAndPublishesOnlyOnOwnerWithoutReplacingNewInput() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.command(TuinkCommand.TAB_NEW);
            var draft = window.active().tabSession();
            Path path = Files.writeString(directory.resolve("initial.txt"), "loaded text");
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            window.frame();
            assertTrue(window.screenRow(window.height - 1).contains("Opening document"));
            assertEquals(List.of(""), draft.model().snapshotLines());
            window.event(new TextInput("my draft"));
            runWorker(jobs);
            assertEquals(2, window.tabs.size(), "The worker cannot publish a document");
            window.frame();
            assertEquals(3, window.tabs.size());
            assertSame(draft, window.active().tabSession());
            assertEquals(List.of("my draft"), draft.model().snapshotLines());
            assertEquals(List.of("loaded text"), window.tabs.getLast().tabSession().model().snapshotLines());
        }
    }

    @Test void initialOpenReusesItsUntouchedEmptyViewAndEscapeCancelsQueuedOpen() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.command(TuinkCommand.TAB_NEW);
            var target = window.active().tabSession();
            Path path = Files.writeString(directory.resolve("initial.txt"), "loaded text");
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            runWorker(jobs); window.frame();
            assertEquals(2, window.tabs.size());
            assertSame(target, window.active().tabSession());
            assertEquals(path, JvmDocumentStorage.pathOf(target.state().getCurrentResource()));
            assertEquals(List.of("loaded text"), target.model().snapshotLines());
            assertNull(window.controller.notificationState().message,
                "A successful CLI open must release the loading notice and retain the normal viewport height");
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            window.command(TuinkCommand.UI_ESCAPE);
            runWorker(jobs); window.frame();
            assertFalse(window.documentIo.busy());
            assertEquals(2, window.tabs.size());
            assertEquals(List.of("loaded text"), target.model().snapshotLines());
        }
    }

    @Test void initialOpenDoesNotClearANewerWarningWhenLoadingFinishes() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.command(TuinkCommand.TAB_NEW);
            Path path = Files.writeString(directory.resolve("initial.txt"), "loaded text");
            window.controller.openInitialPath(path, DocumentOpenMode.DETECT);
            window.controller.notificationState().warning("Keep this warning");
            runWorker(jobs); window.frame();
            assertEquals("Keep this warning", window.controller.notificationState().message);
            assertEquals(path, JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()));
        }
    }

    private static void runWorker(ArrayDeque<Runnable> jobs) throws Exception {
        Thread worker = new Thread(jobs.removeFirst(), "test-initial-open");
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
    }
}
