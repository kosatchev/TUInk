package dev.tuink.editor.backend;

import dev.tuink.editor.storage.DocumentSaveOperations;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.WorkspaceEdit;
import dev.tuink.editor.recovery.RecoveryDocument;
import dev.tuink.editor.recovery.RecoveryCheckpoint;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.command.DocumentCommandTarget;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.PreparedExternalDocument;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.PreparedFormatChange;
import java.util.function.Function;

/**
 * Internal host port consumed by the session owner. Implementations retain their
 * mutable document and registered views; the session never exposes either.
 * Except for stable identity/ownership queries and detached inspection/write,
 * calls require the backend's owner thread.
 */
public interface DocumentBackend extends DocumentSaveOperations {
    DocumentId documentId();
    boolean isOwnerThread();
    ViewId defaultViewId();
    boolean ownsView(ViewId viewId);
    /** Attaches a new logical editing position to the existing document/history. */
    ViewId attachView();
    /** Retires this identity permanently; document operations outlive individual views. */
    void detachView(ViewId viewId);
    long revision();
    /** Advances for document publications, including history/format changes without text edits. */
    long stateRevision();
    ViewSnapshot view(ViewId viewId);
    long viewRevision(ViewId viewId);
    DocumentSnapshot snapshot();
    /** Optional session-only checkpoint capability shared by every view of this document. */
    default dev.tuink.editor.storage.DocumentCheckpoints localHistory() { return null; }
    Status status();
    /** Publishes a host-confirmed location change without changing text, format or the savepoint. */
    boolean relocateResource(ResourceBinding expected, ResourceBinding replacement);
    /** Accepts a detached external version while keeping document history and original-open baseline. */
    default boolean acceptExternal(ResourceBinding expected, DocumentLoad loaded, boolean update) { return false; }
    default PreparedExternalDocument prepareExternal(ResourceBinding expected) {
        throw new UnsupportedOperationException("Detached external comparison is not supported by this backend");
    }
    default boolean acceptExternal(PreparedExternalDocument prepared,
        PreparedExternalDocument.Comparison comparison, boolean update) {
        throw new UnsupportedOperationException("Detached external comparison is not supported by this backend");
    }
    /** Decoder of the last read/committed bytes, unaffected by unsaved format changes or undo. */
    default dev.tuink.editor.storage.DocumentOpenMode reopenMode() {
        return dev.tuink.editor.storage.DocumentOpenMode.DETECT;
    }
    DocumentCommandResult.Applied execute(DocumentCommandTarget target, DocumentCommand command);
    /** Captures detached command work without reading nonresident lines. */
    default PreparedDocumentEdit prepareDocumentEdit(DocumentCommandTarget target, DocumentCommand command) {
        throw new UnsupportedOperationException("Detached document edits are not supported by this backend");
    }
    /** Accepts only a result produced by this exact preparation after the host's revision gates. */
    default DocumentCommandResult.Applied acceptDocumentEdit(PreparedDocumentEdit prepared,
        PreparedDocumentEdit.Completion completion) {
        throw new UnsupportedOperationException("Detached document edits are not supported by this backend");
    }
    /** Captures immutable text and format; validation runs detached from the owner. */
    PreparedFormatChange prepareFormatChange(DocumentFormatSpec spec);
    /** Constant-time end-of-file projection without capturing document text. */
    boolean finalNewline();

    /** Prepare the result against staged text before publishing text/history. */
    <T> T applyWorkspaceEdit(WorkspaceEdit edit, Function<Boolean, T> prepareResult);
    /** One undoable replacement of text and format; resource binding and disk baseline stay unchanged. */
    default <T> T replaceContent(long expectedRevision, dev.tuink.editor.document.ImmutableLineSource source,
            dev.tuink.editor.storage.DocumentFileMetadata metadata, Function<Boolean, T> prepareResult) {
        throw new UnsupportedOperationException("Content replacement is unavailable");
    }
    <T> T undo(Function<Boolean, T> prepareResult);
    <T> T redo(Function<Boolean, T> prepareResult);

    void openPrepared(DocumentLoad loaded);
    RecoveryCheckpoint prepareRecovery(ViewId viewId);
    void restoreRecovery(ViewId viewId, RecoveryDocument checkpoint);
    record Status(ResourceBinding binding, DocumentFileMetadata metadata, boolean dirty, long recoveryRevision) {}
}
