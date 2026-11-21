package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.storage.*;
import dev.tuink.storage.jvm.FileBaseline;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Common resource/range admission. Its caller supplies version, authority and presentation policy. */
record ResourceRangeOpenRequest(Path path, DocumentOpenMode mode, Version version, RangeResolver resolver,
    BooleanSupplier current, Runnable stale) {
    record Version(DocumentId documentId, long revision, long stateRevision, ResourceVersion disk, ResourceId resourceId) {
        Version(DocumentId documentId, long revision, long stateRevision, ResourceVersion disk) { this(documentId, revision, stateRevision, disk, null); }
        static Version disk(ResourceVersion disk) { return new Version(null, -1, -1, disk, null); }
        boolean bindingMatches(ResourceBinding actual) {
            return resourceId == null || actual.resource() != null && resourceId.equals(actual.resource().id());
        }
        boolean diskMatches(ResourceVersion actual) {
            if (disk instanceof FileBaseline expected && actual instanceof FileBaseline observed)
                return expected.byteSize() == observed.byteSize() && expected.sha256().equals(observed.sha256());
            return disk != null && disk.equals(actual);
        }
    }
    record Target(DocumentId documentId, long revision, TextRange range) {
        Target { Objects.requireNonNull(documentId); Objects.requireNonNull(range); }
    }
    @FunctionalInterface interface RangeResolver { TextRange resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException; }
    ResourceRangeOpenRequest {
        path = path == null ? null : path.toAbsolutePath().normalize();
        Objects.requireNonNull(mode); Objects.requireNonNull(version); Objects.requireNonNull(resolver);
        Objects.requireNonNull(current); Objects.requireNonNull(stale);
        if (path == null && version.documentId() == null) throw new IllegalArgumentException("A disk target requires a path");
    }
    Target resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException {
        operation.checkCancelled(); TextRange range = resolver.resolve(snapshot, operation); operation.checkCancelled();
        return new Target(snapshot.documentId(), snapshot.revision(), range);
    }
}
