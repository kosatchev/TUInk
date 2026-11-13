package dev.tuink.editor.recovery;

import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;

/**
 * Immutable owner capture whose text may be materialized on a worker. Creating a
 * checkpoint must not retain a mutable document or view; frontend layout state is
 * captured separately by its host.
 */
@FunctionalInterface
public interface RecoveryCheckpoint {
    RecoveryDocument materialize();

    default RecoveryDocument materialize(StorageOperation operation) throws IOException {
        Objects.requireNonNull(operation, "operation");
        operation.checkCancelled();
        try {
            RecoveryDocument document = materialize();
            operation.checkCancelled();
            return document;
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }
}
