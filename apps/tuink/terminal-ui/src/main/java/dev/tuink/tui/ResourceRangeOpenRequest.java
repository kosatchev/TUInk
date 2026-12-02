package dev.tuink.tui;

import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.workbench.open.ResourceRangeRequest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** TUI filesystem address and feature authority for the shared resource/range admission. */
record ResourceRangeOpenRequest(Path path, DocumentOpenMode mode, ResourceRangeRequest.Version version,
    ResourceRangeRequest.RangeResolver resolver, BooleanSupplier current, Runnable stale) {
    ResourceRangeOpenRequest {
        path = path == null ? null : path.toAbsolutePath().normalize();
        Objects.requireNonNull(mode); Objects.requireNonNull(version); Objects.requireNonNull(resolver);
        Objects.requireNonNull(current); Objects.requireNonNull(stale);
        if (path == null && version.documentId() == null) throw new IllegalArgumentException("A disk target requires a path");
    }
    ResourceRangeRequest workflow() {
        return new ResourceRangeRequest(path == null ? null : JvmDocumentStorage.resource(path), mode, version, resolver);
    }
    ResourceRangeRequest.Target resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException {
        return workflow().resolve(snapshot, operation);
    }
}
