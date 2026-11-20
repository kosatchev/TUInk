package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.search.SearchOptions;
import java.util.Objects;

/** A caller-validated result in the complete source; contains no source ownership or search work. */
record SearchResultTarget(DocumentId documentId, long revision, TextRange range, String query, SearchOptions options) {
    SearchResultTarget {
        Objects.requireNonNull(documentId); Objects.requireNonNull(range);
        Objects.requireNonNull(query); Objects.requireNonNull(options);
    }
    boolean matches(DocumentId id, long textRevision) {
        return documentId.equals(id) && revision == textRevision;
    }
}
