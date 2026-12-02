package dev.tuink.tui;

import dev.tuink.workbench.open.ResourceRangeRequest;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** One search-result admission. Worker range resolution uses immutable text; authority is checked on the owner. */
record SearchResultOpenRequest(Path path, DocumentOpenMode mode, ResourceRangeRequest.Version version, String query, SearchOptions options,
                               boolean notes, String notice, ResourceRangeRequest.RangeResolver resolver, BooleanSupplier current, Runnable stale) {
    SearchResultOpenRequest {
        path = path == null ? null : path.toAbsolutePath().normalize();
        Objects.requireNonNull(mode); Objects.requireNonNull(version); Objects.requireNonNull(query);
        Objects.requireNonNull(options); Objects.requireNonNull(notice); Objects.requireNonNull(resolver);
        Objects.requireNonNull(current); Objects.requireNonNull(stale);
        if (path == null && version.documentId() == null) throw new IllegalArgumentException("A disk result requires a path");
    }
    ResourceRangeOpenRequest resource() {
        return new ResourceRangeOpenRequest(path, mode, version, resolver, current, stale);
    }
}
