package dev.tuink.editor.storage;

import dev.tuink.editor.document.TextReadPendingException;
import java.io.IOException;
import java.util.Objects;

/** Validated exact line separators of an immutable text revision; no mutable document or platform types. */
public interface ImmutableLineSeparatorSource {
    int size();

    /** Opaque identity of the exact stable separator bytes shared by equivalent captures. */
    default Object contentIdentity() { return this; }

    /** Nonblocking access. A missing immutable page throws TextReadPendingException. */
    String get(int index);

    /** Explicit blocking access for a detached storage worker. */
    default String read(int index, StorageOperation operation) throws IOException {
        Objects.requireNonNull(operation, "operation");
        Objects.checkIndex(index, size());
        while (true) {
            operation.checkCancelled();
            try {
                String separator = get(index);
                operation.checkCancelled();
                return separator;
            } catch (TextReadPendingException pending) {
                pending.work().read(operation);
            }
        }
    }
}
