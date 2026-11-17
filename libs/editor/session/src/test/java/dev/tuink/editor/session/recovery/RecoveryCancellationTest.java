package dev.tuink.editor.session.recovery;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class RecoveryCancellationTest {
    @Test
    void undoBeforeWriterStartsSkipsMaterializationAndDoesNotResurrectTheDraft() {
        var tasks = new ArrayDeque<Runnable>();
        var draft = new Draft();
        var store = new Store();
        var recovery = coordinator(draft, store, tasks::addLast);
        recovery.tick(0);
        draft.dirty = false;
        draft.revision++;
        assertNull(recovery.tick(1));
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        assertNull(recovery.finish(List.of(draft), false));
        assertEquals(0, draft.materializations);
        assertEquals(List.of("delete"), store.events);
    }

    @Test
    void confirmedExitCancelsAnUnstartedCaptureWithoutWaitingForTheExecutor() {
        var tasks = new ArrayDeque<Runnable>();
        var draft = new Draft();
        var store = new Store();
        var recovery = coordinator(draft, store, tasks::addLast);
        recovery.tick(0);
        assertNull(recovery.finish(List.of(draft), true));
        assertEquals(1, tasks.size(), "the host can retain a cancelled Runnable after recovery shutdown");
        assertEquals(0, draft.materializations);
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        assertEquals(0, draft.materializations);
        assertEquals(List.of("delete"), store.events);
    }

    @Test
    void undoCancelsRunningPreparationButAFollowingEditStillGetsACheckpoint() throws Exception {
        var draft = new Draft();
        draft.block = true;
        var store = new Store();
        try (var worker = Executors.newSingleThreadExecutor()) {
            var recovery = coordinator(draft, store, worker);
            recovery.tick(0);
            assertTrue(draft.entered.await(2, TimeUnit.SECONDS));
            draft.dirty = false;
            draft.revision++;
            assertNull(recovery.tick(1));
            draft.proceed.countDown();
            assertNull(recovery.finish(List.of(draft), false));
            assertEquals(List.of("delete"), store.events);
            draft.dirty = true;
            draft.revision++;
            draft.text = "latest";
            assertNull(recovery.finish(List.of(draft), false));
            assertEquals(List.of("delete", "save:latest"), store.events);
        } finally { draft.proceed.countDown(); }
    }

    @Test
    void aCommittedIdenticalCheckpointIsReusedButViewChangesAndExplicitRequestsAreSaved() {
        var draft = new Draft();
        var store = new Store();
        var recovery = coordinator(draft, store, Runnable::run);
        recovery.tick(0);
        assertNull(recovery.finish(List.of(draft), false));
        assertEquals(List.of("save:initial"), store.events);
        assertEquals(1, draft.materializations);
        draft.view = 1;
        assertNull(recovery.finish(List.of(draft), false));
        assertEquals(2, draft.materializations);
        recovery.requestCheckpoint();
        assertNull(recovery.finish(List.of(draft), false));
        assertEquals(3, draft.materializations);
        draft.revision++;
        assertNull(recovery.finish(List.of(draft), false));
        assertEquals(4, draft.materializations);
    }

    @Test
    void aFailedSameRevisionWriteIsNotTreatedAsACommittedCheckpoint() {
        var draft = new Draft();
        var store = new Store();
        var recovery = coordinator(draft, store, Runnable::run);
        recovery.tick(0);
        draft.view = 1;
        store.fail = true;
        recovery.requestCheckpoint();
        assertNotNull(recovery.tick(3_000_000_000L));
        store.fail = false;
        assertNull(recovery.finish(List.of(draft), false));
        assertEquals(3, draft.materializations);
    }

    @Test
    void cancellationAfterPublicationFenceCollectsTheRealOutcomeBeforeCleanup() throws Exception {
        var draft = new Draft();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new Store() {
            @Override public void save(String id, String text) throws IOException {
                entered.countDown();
                await(release);
                super.save(id, text);
            }
        };
        try (var worker = Executors.newSingleThreadExecutor()) {
            var recovery = coordinator(draft, store, worker);
            recovery.tick(0);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            draft.dirty = false;
            draft.revision++;
            assertNull(recovery.tick(1));
            assertTrue(store.events.isEmpty());
            release.countDown();
            assertNull(recovery.finish(List.of(draft), true));
            assertEquals(List.of("save:initial", "delete"), store.events);
        } finally { release.countDown(); }
    }

    private static RecoveryCoordinator<String> coordinator(Draft draft, Store store, java.util.concurrent.Executor executor) {
        var recovery = new RecoveryCoordinator<>(store, executor, () -> 0, () -> "draft");
        recovery.synchronize(List.of(draft), RecoveryCoordinator.RemovalDisposition.PRESERVE);
        return recovery;
    }

    private static void await(CountDownLatch latch) throws IOException {
        try { if (!latch.await(5, TimeUnit.SECONDS)) throw new IOException("test release timed out"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IOException(failure); }
    }

    private static final class Draft implements RecoveryParticipant<String> {
        boolean dirty = true, block;
        long revision = 1;
        int view, materializations;
        String text = "initial";
        final CountDownLatch entered = new CountDownLatch(1), proceed = new CountDownLatch(1);
        @Override public DocumentId documentId() { return new DocumentId("draft"); }
        @Override public Status status() { return new Status(dirty, revision); }
        @Override public Object checkpointIdentity() { return view; }
        @Override public PreparedCheckpoint<String> prepareCheckpoint() {
            String captured = text;
            boolean paused = block;
            return new PreparedCheckpoint<>() {
                @Override public String materialize() throws IOException { return materialize(StorageOperation.untracked()); }
                @Override public String materialize(StorageOperation operation) throws IOException {
                    materializations++;
                    if (paused) { entered.countDown(); await(proceed); }
                    operation.checkCancelled();
                    return captured;
                }
            };
        }
    }

    private static class Store implements RecoveryPersistence<String> {
        final List<String> events = new ArrayList<>();
        boolean fail;
        @Override public void save(String id, String text) throws IOException {
            events.add("save:" + text);
            if (fail) throw new IOException("injected save failure");
        }
        @Override public void delete(String id) { events.add("delete"); }
        @Override public void release(String id) { events.add("release"); }
    }
}
