package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.Position;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.DocumentFileMetadata;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagedWindowInputIntegrationTest {
    @TempDir Path directory;

    @Test void aMaintenanceMissCannotPublishAnOldFrameAndResetItsPreparationBudget() throws Exception {
        AtomicBoolean missNextRead = new AtomicBoolean();
        AtomicBoolean readFinished = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 100; }
            @Override public ImmutableText lineText(int line) {
                if (missNextRead.compareAndSet(true, false)) throw new TextReadPendingException(operation -> {
                    started.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new InterruptedIOException("Test preparation was not released");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt(); throw new InterruptedIOException("Test preparation cancelled");
                    }
                    operation.checkCancelled(); readFinished.set(true);
                });
                return ImmutableText.of("row" + line);
            }
        };
        try (var window = new EditorWindowFixture(directory, false, List.of("initial"))) {
            window.ui.gutterDiffModeSetting = GutterDiffMode.DISABLED;
            window.active().tabSession().model().replaceLineSource(source, DocumentFileMetadata.newDocument(100));
            window.frame();
            window.pointer(PointerEvent.Kind.PRESS, 5, 10);
            window.pointer(PointerEvent.Kind.DRAG, window.height + 5, 10);
            Thread.sleep(150);
            missNextRead.set(true);
            window.controller.prepareTurn();
            assertTrue(started.await(2, TimeUnit.SECONDS), "Selection auto-scroll must reach its pending maintenance read");
            window.loop.invalidate();
            var ticket = window.loop.beginFrame();
            assertNotNull(ticket);
            boolean rendered = false;
            try {
                rendered = window.controller.renderFrame(ticket);
                assertFalse(rendered, "An incomplete prepare pass must never publish a stale successful frame");
            } finally {
                window.loop.endFrame(ticket, rendered);
                window.controller.frameEnded(rendered);
            }
            release.countDown();
            window.await(readFinished::get);
        } finally { release.countDown(); }
    }

    @Test void aSuspendedCursorCommandKeepsTextAndTabSwitchesInUserInputOrder() throws Exception {
        var source = new DelayedSource();
        try (var window = new EditorWindowFixture(directory, false, List.of("initial"))) {
            window.ui.gutterDiffModeSetting = GutterDiffMode.DISABLED;
            var original = window.active().tabSession();
            original.model().replaceLineSource(source, DocumentFileMetadata.newDocument(source.lineCount()));
            original.engine().moveCursorTo(new Position(49, 0));
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            assertTrue(source.started.await(2, TimeUnit.SECONDS));
            assertEquals(new Position(49, 0), original.state().getCursor(), "Pending command must restore its cursor before yielding");
            window.event(new TextInput("X"));
            window.event(KeyStroke.of(KeyStroke.Key.N, KeyStroke.Modifier.CTRL));
            window.event(new TextInput("other"));
            assertEquals(1, window.tabs.size(), "Tab switching follows the suspended command in the FIFO");
            source.release.countDown();
            window.await(() -> window.tabs.size() == 2 && window.active().tabSession().model().getLine(0).equals("other"));
            assertEquals("Xrow50", original.model().getLine(50));
            assertEquals("row49", original.model().getLine(49));
            assertEquals(List.of("other"), window.active().tabSession().model().snapshotLines());
        } finally { source.release.countDown(); }
    }

    private static final class DelayedSource implements ImmutableLineSource {
        private final Thread owner = Thread.currentThread();
        private final AtomicBoolean resident = new AtomicBoolean();
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        @Override public int lineCount() { return 100; }
        @Override public ImmutableText lineText(int line) {
            if (line == 50 && !resident.get()) throw new TextReadPendingException(operation -> {
                assertNotSame(owner, Thread.currentThread(), "Page I/O must never run on the owner");
                started.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new InterruptedIOException("Test page was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new InterruptedIOException("Test page read cancelled");
                }
                operation.checkCancelled(); resident.set(true);
            });
            return ImmutableText.of("row" + line);
        }
    }
}
