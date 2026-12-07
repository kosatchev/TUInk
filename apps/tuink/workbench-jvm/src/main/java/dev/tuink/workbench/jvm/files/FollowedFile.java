package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.PreparedExternalDocument;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.nio.file.Files;

/** A live reader's location and decoding policy, independent of its editor's last published version. */
public record FollowedFile(DocumentResource resource, DocumentOpenMode mode, ResourceMode resourceMode) {
    /** A destructive operation needs a complete, stable version, including bytes beyond the last poll. */
    Removal prepareRemoval(PreparedExternalDocument input) throws IOException {
        if (input == null || Files.size(JvmDocumentStorage.pathOf(resource)) > JvmDocumentStorage.MAX_DOCUMENT_BYTES)
            throw new IOException("Cannot keep a complete draft. Close the log before deleting " + resource.nameHint());
        var operation = StorageOperation.untracked();
        DocumentLoad loaded = resource.storage().load(resource, mode, false, new DocumentOpenContext(resourceMode, operation));
        if (loaded.baseline().equals(input.binding().version())) return null;
        var comparison = input.compare(loaded, operation);
        if (!comparison.eligible() || comparison.cancelled())
            throw new IOException("Could not prepare the log draft. Retry deleting " + resource.nameHint());
        return new Removal(input, comparison, loaded);
    }

    public record Removal(PreparedExternalDocument input, PreparedExternalDocument.Comparison comparison, DocumentLoad loaded) {
        void publish(EditorDocumentSession editor) {
            if (editor.status().dirty()) return;
            // Preserve undo when the original view still owns the comparison. A changed viewport
            // can reject its projected positions even when the editor is still clean.
            if (!editor.acceptExternal(input, comparison, true)) editor.openPrepared(loaded);
        }
    }
}
