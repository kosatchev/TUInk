package dev.tuink.workbench.open;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.editor.storage.*;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** Versioned resource/range admission shared by search and navigation frontends. */
public record ResourceRangeRequest(DocumentResource resource, DocumentOpenMode mode, Version version, RangeResolver resolver) {
    public record Version(DocumentId documentId, long revision, long stateRevision, ResourceVersion disk, ResourceId resourceId) {
        public Version(DocumentId documentId, long revision, long stateRevision, ResourceVersion disk) {
            this(documentId, revision, stateRevision, disk, null);
        }
        public static Version disk(ResourceVersion disk) { return new Version(null, -1, -1, disk, null); }
        public boolean bindingMatches(ResourceBinding actual) {
            return resourceId == null || actual.resource() != null && resourceId.equals(actual.resource().id());
        }
        public boolean diskMatches(ResourceVersion actual) {
            if (disk == null || actual == null) return false;
            var expected = disk.contentFingerprint(); var observed = actual.contentFingerprint();
            return expected != null && observed != null ? expected.equals(observed) : disk.equals(actual);
        }
    }
    public record Target(DocumentId documentId, long revision, TextRange range) {
        public Target { Objects.requireNonNull(documentId); Objects.requireNonNull(range); }
    }
    @FunctionalInterface public interface RangeResolver {
        TextRange resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException;
    }
    public record Read(DocumentLoad loaded, FrozenDocumentSource source, Target target) {
        public Read { Objects.requireNonNull(loaded); Objects.requireNonNull(source); Objects.requireNonNull(target); }
    }

    public ResourceRangeRequest {
        Objects.requireNonNull(mode); Objects.requireNonNull(version); Objects.requireNonNull(resolver);
        if (resource == null && version.documentId() == null) throw new IllegalArgumentException("A disk target requires a resource");
    }

    /** Only immutable text and a cancellable resolver are used on the worker. */
    public Target resolve(DocumentSnapshot snapshot, StorageOperation operation) throws IOException {
        operation.checkCancelled();
        TextRange range = resolver.resolve(snapshot, operation);
        operation.checkCancelled();
        return new Target(snapshot.documentId(), snapshot.revision(), range);
    }

    /** Captures a matching live owner; a changed or dirty disk-derived result is refused. */
    public Live capture(EditorDocumentSession document, ViewId view) {
        Objects.requireNonNull(document); Objects.requireNonNull(view);
        if (!document.ownsView(view)) return null;
        var snapshot = document.snapshot(); var binding = document.binding();
        boolean matches = version.documentId() != null
            ? version.documentId().equals(snapshot.documentId()) && version.revision() == snapshot.revision()
                && version.bindingMatches(binding)
                && (version.stateRevision() < 0 || version.stateRevision() == document.status().recoveryRevision())
            : !document.status().dirty() && version.diskMatches(binding.version());
        return matches ? new Live(this, document, view, snapshot, binding) : null;
    }

    public boolean canReuse(FrozenDocumentSession document) {
        var source = document.source();
        return !document.hasLocalEdits() && !document.io().busy() && version.diskMatches(source.binding().version())
            && (mode == DocumentOpenMode.DETECT || mode == source.reopenMode());
    }

    public Read read(PreparedDocumentOpen prepared, StorageOperation operation) throws IOException {
        if (version.documentId() != null) throw new IOException("The result's document is no longer open");
        if (resource == null || !resource.id().equals(prepared.resource().id()))
            throw new IllegalArgumentException("Read preparation belongs to another resource");
        if (mode != prepared.mode()) throw new IllegalArgumentException("Read preparation uses another decoder");
        operation.checkCancelled();
        var loaded = prepared.read(); operation.checkCancelled();
        if (!version.diskMatches(loaded.baseline())) throw new IOException("Resource version changed before admission");
        var snapshot = DocumentSnapshot.fromSource(new DocumentId(UUID.randomUUID().toString()), 0, loaded.source());
        var source = new FrozenDocumentSource(snapshot, loaded.metadata(),
            new ResourceBinding(loaded.resource(), loaded.disposition(), loaded.baseline()), DocumentOpenMode.forMetadata(loaded.metadata()));
        return new Read(loaded, source, resolve(snapshot, operation));
    }

    /** The frontend additionally checks workspace membership, presentation lifetime and input intent. */
    public record Live(ResourceRangeRequest request, EditorDocumentSession document, ViewId view,
                       DocumentSnapshot snapshot, ResourceBinding binding) {
        public boolean current() {
            var expected = request.version();
            return document.ownsView(view) && snapshot.revision() == document.commandTarget(view).revision()
                && binding.equals(document.binding()) && expected.bindingMatches(document.binding())
                && (expected.stateRevision() < 0 || expected.stateRevision() == document.status().recoveryRevision());
        }
        public Target resolve(StorageOperation operation) throws IOException { return request.resolve(snapshot, operation); }
    }
}
