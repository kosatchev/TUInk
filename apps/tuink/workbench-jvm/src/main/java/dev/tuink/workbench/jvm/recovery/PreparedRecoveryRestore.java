package dev.tuink.workbench.jvm.recovery;

import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.workbench.jvm.recovery.RecoveryStore;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Detached recovery reads; returned Entry records expose already prepared immutable snapshots. */
public record PreparedRecoveryRestore(List<RecoveryStore.Entry> entries, List<RecoveryStore.PendingSnapshot> failed,
    List<String> failureDetails) {
    public static PreparedRecoveryRestore read(List<RecoveryStore.PendingSnapshot> pending, StorageOperation operation)
        throws IOException {
        var prepared = new ArrayList<RecoveryStore.Entry>();
        var failed = new ArrayList<RecoveryStore.PendingSnapshot>();
        var details = new ArrayList<String>();
        for (var entry : pending) {
            operation.checkCancelled();
            try {
                prepared.add(RecoveryStore.materialize(entry, operation));
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                operation.checkCancelled();
                failed.add(entry);
                details.add(entry.id() + ": " + (failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage()));
            }
        }
        operation.checkCancelled();
        return new PreparedRecoveryRestore(List.copyOf(prepared), List.copyOf(failed), List.copyOf(details));
    }
}
