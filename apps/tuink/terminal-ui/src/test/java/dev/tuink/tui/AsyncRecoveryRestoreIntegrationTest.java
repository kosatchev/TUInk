package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.core.RecoverySnapshot;
import dev.tuink.workbench.jvm.recovery.RecoveryStore;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AsyncRecoveryRestoreIntegrationTest {
    @TempDir Path directory;

    @Test void restoreReadsOnlyOnWorkerAndPublishesItsPreparedSnapshotOnOwner() throws Exception {
        Thread owner = Thread.currentThread();
        var reads = new AtomicInteger();
        var pending = pending(owner, reads);
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("current"), List.of(pending), null, jobs::add)) {
            window.event(new TextInput("y"));
            assertEquals(0, reads.get());
            assertEquals(1, window.tabs.size());
            assertTrue(window.documentIo.busy());
            runWorker(jobs);
            assertEquals(1, window.tabs.size(), "Worker cannot construct or publish an editor tab");
            window.frame();
            assertEquals(1, reads.get());
            assertEquals(2, window.tabs.size());
            assertEquals(List.of("recovered"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.promptText().contains("Unsaved drafts:"));
        }
    }

    @Test void escapeBeforeWorkerExecutionKeepsDraftAndLateResultCannotCreateATab() throws Exception {
        var reads = new AtomicInteger();
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("current"),
                List.of(pending(Thread.currentThread(), reads)), null, jobs::add)) {
            window.event(new TextInput("y"));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            runWorker(jobs); window.frame();
            assertEquals(0, reads.get());
            assertEquals(1, window.tabs.size());
            assertEquals(List.of("current"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.documentIo.busy());
        }
    }

    private static RecoveryStore.PendingSnapshot pending(Thread owner, AtomicInteger reads) {
        return new RecoveryStore.PendingSnapshot() {
            @Override public String id() { return "detached-restore"; }
            @Override public RecoverySnapshot snapshot() {
                assertNotSame(owner, Thread.currentThread(), "Recovery I/O must never run on the owner");
                reads.incrementAndGet();
                return new RecoverySnapshot(List.of("recovered"), new dev.tuink.core.Position(0, 0),
                    new dev.tuink.core.ViewportState(0, 0, 0, 0), null, true, null,
                    dev.tuink.editor.storage.SaveDisposition.CREATE_NEW,
                    dev.tuink.editor.storage.DocumentFileMetadata.newDocument(1), null, java.time.Instant.EPOCH);
            }
        };
    }

    private static void runWorker(ArrayDeque<Runnable> jobs) throws Exception {
        Thread worker = new Thread(jobs.removeFirst(), "test-recovery-restore");
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
    }
}
