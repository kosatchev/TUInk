package dev.tuink.workbench.jvm.recovery;

import dev.tuink.core.RecoverySnapshot;
import dev.tuink.editor.session.recovery.RecoveryCoordinator;
import dev.tuink.editor.session.recovery.RecoveryParticipant;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;

/** Shared autosave executor, discovery cleanup and shutdown; hosts supply prepared participants. */
public class RecoveryAutosaveService {
    private final RecoveryCoordinator<RecoverySnapshot> coordinator;
    private final RecoveryPersistence persistence;
    private final java.util.concurrent.atomic.AtomicReference<String> discoveryCleanupWarning =
        new java.util.concurrent.atomic.AtomicReference<>();
    private volatile Runnable completionSignal = () -> {};
    private final ExecutorService ownedWorker;

    public RecoveryAutosaveService(RecoveryStore store) {
        this(new RecoveryPersistence() {
            @Override public void save(String id, RecoverySnapshot snapshot) throws IOException { store.save(id, snapshot); }
            @Override public void save(String id, RecoverySnapshot snapshot,
                dev.tuink.editor.storage.StorageOperation operation) throws IOException { store.save(id, snapshot, operation); }
            @Override public void delete(String id) throws IOException { store.delete(id); }
            @Override public void release(String id) throws IOException { store.release(id); }
            @Override public RecoveryStore.DiscoveryResult discoverAvailable() throws IOException {
                return store.discoverAvailable();
            }
        });
    }

    public RecoveryAutosaveService(RecoveryPersistence store) { this(store, System::nanoTime); }
    public RecoveryAutosaveService(RecoveryPersistence store, LongSupplier clock) {
        this(store, clock, newRecoveryWorker(), true);
    }
    public RecoveryAutosaveService(RecoveryPersistence store, Executor executor) { this(store, System::nanoTime, executor); }
    public RecoveryAutosaveService(RecoveryPersistence store, LongSupplier clock, Executor executor) {
        this(store, clock, executor, false);
    }
    private RecoveryAutosaveService(RecoveryPersistence store, LongSupplier clock, Executor executor, boolean ownsWorker) {
        persistence = Objects.requireNonNull(store, "store");
        coordinator = new RecoveryCoordinator<>(store, executor, clock);
        ownedWorker = ownsWorker ? (ExecutorService) executor : null;
    }

    public RecoveryStore.DiscoveryResult discoverAvailable() throws IOException {
        return persistence.discoverAvailable();
    }

    /** Worker-only disposal of newly claimed drafts whose prompt was never published. */
    public void releaseDiscovered(RecoveryStore.DiscoveryResult discovered) {
        if (discovered == null) return;
        for (var entry : discovered.entries()) {
            try {
                persistence.release(entry.id());
            } catch (IOException | RuntimeException failure) {
                if (discoveryCleanupWarning.compareAndSet(null,
                    "Could not release recovery draft " + entry.id() + "; its data was kept: " + failure.getMessage())) {
                    completionSignal.run();
                }
            }
        }
    }

    public String takeDiscoveryCleanupWarning() { return discoveryCleanupWarning.getAndSet(null); }

    private static ExecutorService newRecoveryWorker() {
        return Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "tuink-recovery-writer");
            thread.setDaemon(true);
            return thread;
        });
    }

    public DeletionResult deleteEntries(List<? extends RecoveryStore.PendingSnapshot> entries) {
        var result = coordinator.deleteEntries(entries.stream().map(RecoveryStore.PendingSnapshot::id).toList());
        var failedIds = result.failures().stream().map(RecoveryCoordinator.EntryFailure::entryId).toList();
        return new DeletionResult(result.completedCount(), entries.stream().filter(entry -> failedIds.contains(entry.id()))
            .map(RecoveryStore.PendingSnapshot.class::cast).toList(), details(result));
    }

    public ReleaseResult releaseEntries(List<? extends RecoveryStore.PendingSnapshot> entries) {
        var result = coordinator.releaseEntries(entries.stream().map(RecoveryStore.PendingSnapshot::id).toList());
        var failedIds = result.failures().stream().map(RecoveryCoordinator.EntryFailure::entryId).toList();
        return new ReleaseResult(entries.stream().filter(entry -> failedIds.contains(entry.id()))
            .map(RecoveryStore.PendingSnapshot.class::cast).toList(), details(result));
    }

    private static List<String> details(RecoveryCoordinator.BatchResult result) {
        return result.failures().stream().map(item -> item.entryId() + ": "
            + (item.error().getMessage() == null ? item.error().getClass().getSimpleName() : item.error().getMessage())).toList();
    }

    public record ReleaseResult(List<RecoveryStore.PendingSnapshot> failedEntries, List<String> failureDetails) {
        public ReleaseResult { failedEntries = List.copyOf(failedEntries); failureDetails = List.copyOf(failureDetails); }
        public boolean successful() { return failedEntries.isEmpty(); }
        public String failureMessage() {
            return successful() ? "" : "Failed to postpone " + failedEntries.size()
                + " recovery snapshot(s); their data was kept for retry or restore: " + String.join("; ", failureDetails);
        }
    }

    public record DeletionResult(int deletedCount, List<RecoveryStore.PendingSnapshot> failedEntries, List<String> failureDetails) {
        public DeletionResult { failedEntries = List.copyOf(failedEntries); failureDetails = List.copyOf(failureDetails); }
        public boolean successful() { return failedEntries.isEmpty(); }
        public String failureMessage() {
            return successful() ? "" : "Failed to discard " + failedEntries.size()
                + " recovery snapshot(s); they were kept for retry or restore: " + String.join("; ", failureDetails);
        }
    }
    public void synchronize(List<RecoveryParticipant<RecoverySnapshot>> participants) {
        coordinator.synchronize(participants, RecoveryCoordinator.RemovalDisposition.DISCARD);
    }
    public RecoveryCoordinator.PreparedRestoration<RecoverySnapshot> prepareRestore(
        List<RecoveryCoordinator.RestoredParticipant<RecoverySnapshot>> participants, long now) {
        return coordinator.prepareRestoration(participants, now);
    }
    public void publishRestore(RecoveryCoordinator.PreparedRestoration<RecoverySnapshot> prepared) {
        coordinator.publishRestoration(prepared);
    }
    public String tick(long now) { return coordinator.tick(now); }
    /** Both the checkpoint writer and detached discovery cleanup may publish owner work. */
    public void onCompletion(Runnable signal) {
        coordinator.onCompletion(signal);
        completionSignal = signal;
    }
    public long nanosUntilWakeup(long now) { return coordinator.nanosUntilWakeup(now); }
    public String finish(List<RecoveryParticipant<RecoverySnapshot>> participants, boolean exitConfirmed) {
        try { return coordinator.finish(participants, exitConfirmed); }
        finally { if (ownedWorker != null) ownedWorker.shutdown(); }
    }
}
