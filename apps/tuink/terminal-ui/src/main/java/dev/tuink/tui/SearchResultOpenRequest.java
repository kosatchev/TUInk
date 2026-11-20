package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceVersion;
import dev.tuink.editor.storage.ResourceId;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.FileBaseline;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** One search-result admission. Worker range resolution uses immutable text; authority is checked on the owner. */
record SearchResultOpenRequest(Path path, DocumentOpenMode mode, Version version, String query, SearchOptions options,
                               boolean notes, String notice, RangeResolver resolver, BooleanSupplier current, Runnable stale) {
    record Version(DocumentId documentId, long revision, long stateRevision, ResourceVersion disk, ResourceId resourceId) {
        Version(DocumentId documentId, long revision, long stateRevision, ResourceVersion disk) {
            this(documentId, revision, stateRevision, disk, null);
        }
        static Version disk(ResourceVersion version) { return new Version(null, -1, -1, version, null); }
        boolean bindingMatches(ResourceBinding actual) {
            return resourceId == null || actual.resource() != null && resourceId.equals(actual.resource().id());
        }
        boolean diskMatches(ResourceVersion actual) {
            if (disk instanceof FileBaseline expected && actual instanceof FileBaseline observed)
                return expected.byteSize() == observed.byteSize() && expected.sha256().equals(observed.sha256());
            return disk != null && disk.equals(actual);
        }
    }
    @FunctionalInterface interface RangeResolver {
        TextRange resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException;
    }
    SearchResultOpenRequest {
        path = path == null ? null : path.toAbsolutePath().normalize();
        Objects.requireNonNull(mode); Objects.requireNonNull(version); Objects.requireNonNull(query);
        Objects.requireNonNull(options); Objects.requireNonNull(notice); Objects.requireNonNull(resolver);
        Objects.requireNonNull(current); Objects.requireNonNull(stale);
        if (path == null && version.documentId() == null) throw new IllegalArgumentException("A disk result requires a path");
    }
    SearchResultTarget resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException {
        operation.checkCancelled();
        var range = resolver.resolve(snapshot, operation);
        operation.checkCancelled();
        return new SearchResultTarget(snapshot.documentId(), snapshot.revision(), range, query, options);
    }
}
