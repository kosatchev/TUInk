package dev.tuink.editor.storage;

import dev.tuink.editor.document.DocumentId;
import java.io.IOException;

/** Immutable external-version input; comparison runs on a worker before owner publication. */
public interface PreparedExternalDocument {
    DocumentId documentId();
    ResourceBinding binding();
    Comparison compare(DocumentLoad loaded, StorageOperation operation) throws IOException;

    /** Opaque evidence accepted only by the originating preparation and document revision. */
    interface Comparison {
        boolean eligible();
        boolean changed();
        boolean cancelled();
    }
}
