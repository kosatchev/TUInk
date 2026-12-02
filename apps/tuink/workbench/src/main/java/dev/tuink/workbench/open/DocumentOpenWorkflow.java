package dev.tuink.workbench.open;

import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.storage.AmbiguousDocumentEncodingException;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import java.io.IOException;
import java.util.Objects;

/** Shared open admission. A frontend resolves aliases and publishes accepted loads in its workspace. */
public final class DocumentOpenWorkflow {
    private DocumentOpenWorkflow() { }

    @FunctionalInterface
    public interface Existing {
        Existing NONE = (requested, observed) -> null;
        /** Observed is null before a read or after a failure; otherwise use the identity actually read. */
        ViewId find(DocumentResource requested, DocumentLoad observed);
    }

    public record Request(PreparedDocumentOpen operation) {
        public Request { Objects.requireNonNull(operation); }
        public DocumentLoad read() throws IOException { return operation.read(); }
        public void cancel() { operation.cancel(); }
    }

    public sealed interface Result permits Read, Activate, Opened, EncodingRequired, Failed, Cancelled { }
    public record Read(Request request) implements Result { public Read { Objects.requireNonNull(request); } }
    public record Activate(ViewId view) implements Result { public Activate { Objects.requireNonNull(view); } }
    /** The matching PreparedDocumentOpen has already admitted this exact load. */
    public record Opened(DocumentLoad loaded) implements Result { public Opened { Objects.requireNonNull(loaded); } }
    public record EncodingRequired(DocumentResource resource, DocumentOpenMode suggestedMode) implements Result {
        public EncodingRequired { Objects.requireNonNull(resource); Objects.requireNonNull(suggestedMode); }
    }
    public record Failed(IOException failure) implements Result { public Failed { Objects.requireNonNull(failure); } }
    public record Cancelled() implements Result { }

    public static Result begin(PreparedDocumentOpen operation, Existing existing) {
        Objects.requireNonNull(operation); Objects.requireNonNull(existing);
        if (operation.cancelled()) return new Cancelled();
        var view = existing.find(operation.resource(), null);
        if (view != null) { operation.cancel(); return new Activate(view); }
        return new Read(new Request(operation));
    }

    /** Startup may reuse only an unchanged unbound owner, or one allocated specifically for this open. */
    public static boolean canReplace(EditorDocumentSession document, ViewId view, long revision, boolean allocatedForOpen) {
        if (document == null || !document.ownsView(view)) return false;
        var status = document.status();
        return (allocatedForOpen || document.commandTarget(view).revision() == revision)
            && status.binding().resource() == null && !status.dirty();
    }

    public static Result complete(Request request, DocumentLoad loaded, IOException failure, Existing existing) {
        Objects.requireNonNull(request); Objects.requireNonNull(existing);
        if (request.operation().cancelled()) return new Cancelled();
        if ((loaded == null) == (failure == null))
            throw new IllegalArgumentException("An open completion requires either loaded text or a failure");
        if (loaded != null) {
            loaded = request.operation().accept(loaded);
            if (loaded == null) return new Cancelled();
        } else request.cancel();

        // An owner admitted while the read was running takes precedence over another document allocation.
        var view = existing.find(request.operation().resource(), loaded);
        if (view != null) return new Activate(view);
        if (loaded != null) return new Opened(loaded);
        if (failure instanceof AmbiguousDocumentEncodingException)
            return new EncodingRequired(request.operation().resource(), DocumentOpenMode.UTF_16LE);
        return new Failed(failure);
    }
}
