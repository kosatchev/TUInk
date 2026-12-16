package dev.tuink.workbench.save;

import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.DocumentEncodingException;
import dev.tuink.editor.storage.SaveDisposition;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import dev.tuink.workbench.save.SaveQuestion.Continuation;
import dev.tuink.workbench.save.SaveQuestion.Format;

/** Shared save decisions. Frontends supply resource advice and render typed questions/effects. */
public final class DocumentSaveWorkflow {
    private DocumentSaveWorkflow() { }

    public sealed interface Owner permits View, Presentation { }
    public record View(ViewId id) implements Owner { public View { Objects.requireNonNull(id); } }
    public record Presentation(PresentationId id) implements Owner { public Presentation { Objects.requireNonNull(id); } }
    public record Document(Owner id, DocumentSaveSubject subject) {
        public Document { Objects.requireNonNull(id); Objects.requireNonNull(subject); }
        public boolean dirty() {
            return subject instanceof EditorDocumentSession live ? live.status().dirty() : subject.unsavedExternalChanges();
        }
    }

    /** Resource advice and target-name drafts belong to the application/platform adapter, not the engine. */
    public interface Services {
        void prepare(Document document) throws IOException;
        boolean requiresTarget(DocumentResource resource);
        boolean readOnly(DocumentResource resource);
        String conflict(DocumentSaveSubject saving, DocumentResource target);
        String suggest(Document document, boolean writableCopy);
        String suggestCopy(Document document, DocumentResource source);
        void remember(Document document, String name, Remember kind);
        String name(DocumentResource resource);
        String error(IOException failure);
        String saved(DocumentSaveSubject document);
    }
    public enum Remember { GENERATED, SAVED }

    public record Context(List<Document> documents, int activeIndex, Services services, OverwriteApproval overwriteApproval) {
        public Context { documents = List.copyOf(documents); Objects.requireNonNull(services); }
        public Document activeDocument() { return documents.get(activeIndex); }
        public int indexOf(Owner id) {
            for (int index = 0; index < documents.size(); index++) if (documents.get(index).id().equals(id)) return index;
            return -1;
        }
        public Context at(int index) { return new Context(documents, index, services, overwriteApproval); }
    }

    public enum Choice { SAVE, DISCARD, CANCEL }
    public enum NoticeKind { UNCHANGED, CLEAR, SUCCESS, WARNING, ERROR }
    public record Notice(NoticeKind kind, String message) {
        public static Notice unchanged() { return new Notice(NoticeKind.UNCHANGED, null); }
        public static Notice clear() { return new Notice(NoticeKind.CLEAR, null); }
        public static Notice success(String text) { return new Notice(NoticeKind.SUCCESS, text); }
        public static Notice error(String text) { return new Notice(NoticeKind.ERROR, text); }
    }
    public enum TargetNameKind { NONE, SET_TEXT, CLEAR }
    public record TargetName(TargetNameKind kind, String text) {
        public static TargetName none() { return new TargetName(TargetNameKind.NONE, null); }
        public static TargetName setText(String text) { return new TargetName(TargetNameKind.SET_TEXT, text); }
        public static TargetName clear() { return new TargetName(TargetNameKind.CLEAR, null); }
    }
    public enum SavePurpose { CURRENT, SAVE_AS, QUIT, CLOSE }
    public record SaveSubmission(String filename, long filenameRevision) { }
    public record SaveRequest(Document document, DocumentIoCoordinator.Work operation, SaveQuestion origin, SavePurpose purpose,
                              SaveSubmission submission, boolean externalOverwrite) {
        public SaveRequest(Document document, DocumentIoCoordinator.Work operation, SaveQuestion origin, SavePurpose purpose) {
            this(document, operation, origin, purpose, null, false);
        }
        public SaveRequest inspectExternalOverwrite() throws IOException {
            var work = document.subject().io().beginSaveAs(operation.resource(), SaveDisposition.REPLACE_EXISTING,
                origin.format() == Format.UTF8);
            return new SaveRequest(document, work, origin, purpose, submission, true);
        }
        public boolean inspecting() { return operation.kind() == DocumentIoCoordinator.WorkKind.INSPECT; }
        public DocumentIoCoordinator.Completion perform() throws IOException { return operation.perform(); }
        public DocumentIoCoordinator.Transition accept(DocumentIoCoordinator.Completion completion, IOException failure) {
            var io = document.subject().io();
            return failure == null ? io.accept(operation, completion) : io.reject(operation, failure);
        }
    }
    public record OverwriteApproval(SaveRequest request, DocumentIoCoordinator.Confirmation inspection) { }
    public record Result(boolean running, SaveQuestion question, Owner activate, Owner close,
                         TargetName filename, Notice notice, boolean resourceChanged, boolean requestTarget,
                         SaveRequest pendingSave, OverwriteApproval overwriteApproval) { }

    /** The platform adapter may reject a target before entering its provider's inspection. */
    public static final class ReadOnlyTarget extends IOException {
        private final DocumentResource target;
        public ReadOnlyTarget(DocumentResource target, String message) { super(message); this.target = target; }
        public DocumentResource target() { return target; }
    }

    private static Result result(Context context, boolean running, SaveQuestion question, int activate, int close,
        TargetName name, Notice notice, boolean changed, boolean target) {
        return result(context, running, question, activate, close, name, notice, changed, target, null, null);
    }
    private static Result result(Context context, boolean running, SaveQuestion question, int activate, int close,
        TargetName name, Notice notice, boolean changed, boolean target, SaveRequest pending) {
        return result(context, running, question, activate, close, name, notice, changed, target, pending, null);
    }
    private static Result result(Context context, boolean running, SaveQuestion question, int activate, int close,
        TargetName name, Notice notice, boolean changed, boolean target, SaveRequest pending, OverwriteApproval approval) {
        return new Result(running, question, ownerAt(context, activate), ownerAt(context, close), name, notice, changed, target, pending, approval);
    }
    private static Owner ownerAt(Context context, int index) { return index < 0 ? null : context.documents().get(index).id(); }

    public static Result saveCurrent(Context context) {
        Document tab = context.activeDocument();
        try {
            context.services().prepare(tab);
            return pending(new SaveRequest(tab, tab.subject().io().beginBackgroundSave(), SaveQuestion.none(), SavePurpose.CURRENT));
        } catch (IOException error) {
            if (error instanceof DocumentEncodingException) {
                return offerUtf8(context, context.activeIndex(), SaveQuestion.targetName(), error, true);
            }
            return result(SaveQuestion.none(), Notice.error(context.services().error(error)));
        }
    }

    public static Result overwrite(Context context, SaveQuestion modal, Choice choice) {
        OverwriteApproval approval = context.overwriteApproval();
        if (approval != null && !matchesApproval(context, modal, approval)) {
            return retainOverwrite(approval);
        }
        return switch (choice) {
            case SAVE -> approveOverwrite(context, modal);
            case DISCARD -> cancelOverwrite(context, modal, approval != null && approval.request().externalOverwrite() ? SaveQuestion.none() : modal.backToTarget());
            case CANCEL -> cancelOverwrite(context, modal, SaveQuestion.none());
        };
    }

    private static Result cancelOverwrite(Context context, SaveQuestion source, SaveQuestion next) {
        OverwriteApproval approval = context.overwriteApproval();
        if (approval != null && matchesApproval(context, source, approval)) {
            approval.request().document().subject().io().cancel(approval.inspection());
        }
        return result(next, Notice.clear());
    }

    private static boolean matchesApproval(Context context, SaveQuestion modal, OverwriteApproval approval) {
        Owner target = modal.target() == null ? context.activeDocument().id() : modal.target();
        return approval.request().document().id().equals(target)
            && java.util.Objects.equals(approval.inspection().requestedResource().id(),
                modal.overwrite() == null ? null : modal.overwrite().id());
    }

    private static Result retainOverwrite(OverwriteApproval approval) {
        SaveQuestion modal = overwriteOrigin(approval.request(), approval.request().origin())
            .confirmOverwrite(approval.inspection().requestedResource())
            .bindTo(approval.request().document().id());
        return new Result(true, modal, null, null, TargetName.none(),
            Notice.unchanged(), false, false, null, approval);
    }

    private static Result approveOverwrite(Context context, SaveQuestion modal) {
        OverwriteApproval approval = context.overwriteApproval();
        int target = modal.target() == null ? context.activeIndex() : context.indexOf(modal.target());
        if (target < 0) return cancelledDialog(context, modal);
        context = context.at(target);
        if (approval == null || !matchesApproval(context, modal, approval)) {
            return result(modal.backToTarget(), Notice.error("Save target was not inspected. Choose the target again."));
        }
        return approveTarget(context, approval.request(), approval.inspection(), modal);
    }

    public static Result encodingChoice(SaveQuestion modal, Choice choice) {
        return choice == Choice.SAVE
            ? new Result(true, modal.utf8Target(), null, null, TargetName.none(),
                Notice.clear(), false, true, null, null)
            : result(SaveQuestion.none(), Notice.clear());
    }

    public static Result saveAs(Context context, SaveQuestion modal, DocumentResource target, SaveDisposition disposition) {
        int owner = modal.target() == null ? context.activeIndex() : context.indexOf(modal.target());
        if (!validIndex(context, owner)) return cancelledDialog(context, modal);
        context = context.at(owner);
        Document tab = context.activeDocument();
        // Reject known workspace owners before starting the detached inspection.
        String conflict = workspaceSaveConflict(context, target);
        if (conflict != null) {
            SaveQuestion retry = modal.isOverwrite() ? modal.backToTarget() : modal;
            return result(context, true, retry, -1, -1, TargetName.none(),
                Notice.error(conflict), false, true);
        }
        try {
            context.services().prepare(tab);
            return pending(new SaveRequest(tab,
                tab.subject().io().beginSaveAs(target, disposition,
                    modal.format() == Format.UTF8),
                modal, SavePurpose.SAVE_AS));
        } catch (IOException error) {
            if (error instanceof DocumentEncodingException && modal.format() != Format.UTF8) {
                return offerUtf8(context, context.activeIndex(), modal, error, false);
            }
            return result(context, true, modal, -1, -1, TargetName.none(),
                Notice.error(context.services().error(error)), false, modal.isTarget());
        }
    }

    public static Result complete(Context context, SaveRequest request, DocumentIoCoordinator.Completion completed, IOException failure) {
        return complete(context, request, request.accept(completed, failure));
    }

    public static Result complete(Context context, SaveRequest request, DocumentIoCoordinator.Transition transition) {
        DocumentIoCoordinator io = request.document().subject().io();
        if (transition instanceof DocumentIoCoordinator.Ignored) {
            return result(SaveQuestion.none(), Notice.unchanged());
        }
        int index = context.indexOf(request.document().id());
        if (index < 0) {
            SaveRequest handedOff = handoffToSurvivingDocumentView(context, request);
            if (handedOff != null) { request = handedOff; index = context.indexOf(request.document().id()); }
        }
        if (index < 0) {
            io.cancel(request.operation());
            return result(SaveQuestion.none(), Notice.error("Save completed for a document that is no longer open"));
        }
        SaveQuestion origin = request.origin();
        if (transition instanceof DocumentIoCoordinator.Approval approval) {
            DocumentIoCoordinator.Confirmation inspection = approval.confirmation();
            Context owner = context.at(index);
            String conflict = workspaceSaveConflict(owner, inspection.physicalResource());
            if (conflict != null) {
                io.cancel(inspection);
                return result(context, true, saveAsOrigin(origin), index, -1, TargetName.none(),
                    Notice.error(conflict), false, true);
            }
            if (inspection.requiresOverwriteConfirmation() || request.externalOverwrite()) {
                SaveQuestion confirmation = overwriteOrigin(request, origin)
                    .confirmOverwrite(inspection.requestedResource());
                if (request.externalOverwrite()) confirmation = confirmation.bindTo(request.document().id());
                return result(context, true, confirmation, index, -1, TargetName.none(),
                    Notice.clear(), false, false, null, new OverwriteApproval(request, inspection));
            }
            return approveTarget(owner, request, inspection, saveAsOrigin(origin));
        }
        if (transition instanceof DocumentIoCoordinator.Failed failed) {
            IOException failure = failed.failure();
            if (!request.externalOverwrite() && failure instanceof dev.tuink.editor.storage.ExternalFileChangedException) {
                try { return pending(request.inspectExternalOverwrite()); }
                catch (IOException unavailable) { failure = unavailable; }
            }
            if (failure instanceof ReadOnlyTarget readOnly) {
                String suggestion = suggestWritableName(context, index, readOnly.target);
                context.services().remember(request.document(), suggestion, Remember.GENERATED);
                return result(context, true, saveAsOrigin(origin), index, -1,
                    TargetName.setText(suggestion),
                    Notice.error(context.services().error(failure)), false, true);
            }
            if (failure instanceof DocumentEncodingException && origin.format() != Format.UTF8) {
                SaveQuestion conversion = switch (request.purpose()) {
                    case CURRENT -> SaveQuestion.targetName();
                    case QUIT -> SaveQuestion.targetForQuit();
                    case CLOSE -> SaveQuestion.targetForClose(context.documents().get(index).id());
                    case SAVE_AS -> origin;
                };
                if (origin.target() != null) conversion = conversion.bindTo(request.document().id());
                return offerUtf8(context, index, conversion, failure, request.purpose() != SavePurpose.SAVE_AS);
            }
            SaveQuestion retry = switch (request.purpose()) {
                case CURRENT -> SaveQuestion.none();
                case QUIT -> SaveQuestion.quit();
                case CLOSE -> SaveQuestion.closeConfirm(context.documents().get(index).id());
                case SAVE_AS -> saveAsOrigin(origin);
            };
            if (origin.target() != null) retry = retry.bindTo(request.document().id());
            return result(context, true, retry, index, -1, TargetName.none(),
                Notice.error(context.services().error(failure)), false, retry.isTarget());
        }
        if (!(transition instanceof DocumentIoCoordinator.Saved)) {
            throw new IllegalStateException("Unexpected save transition: " + transition);
        }
        rememberSavedResource(context, request.document(), request.document().subject().binding().resource());
        Notice notice = Notice.success(context.services().saved(request.document().subject()));
        return switch (request.purpose()) {
            case CURRENT -> result(SaveQuestion.none(), notice);
            case QUIT -> continueQuit(context, notice, TargetName.none());
            case CLOSE -> result(context, true, SaveQuestion.none(), -1, index,
                TargetName.none(), notice, false, false);
            case SAVE_AS -> {
                Result continuation = afterSuccessfulSave(context, origin, notice);
                TargetName filename =
                    continuation.filename().kind() == TargetNameKind.NONE
                        ? TargetName.clear() : continuation.filename();
                yield result(context, continuation.running(), continuation.question(), context.indexOf(continuation.activate()),
                    context.indexOf(continuation.close()), filename, continuation.notice(), true,
                    continuation.requestTarget(), continuation.pendingSave());
            }
        };
    }

    /** Explicit document-level policy for callers that choose an outcome handoff.
     * The window controller does not invoke completion for retired UI recipients. */
    private static SaveRequest handoffToSurvivingDocumentView(Context context, SaveRequest request) {
        for (Document surviving : context.documents()) {
            if (surviving.subject() == request.document().subject())
                return new SaveRequest(surviving, request.operation(),
                    survivingOrigin(request.origin(), surviving.id()),
                    request.purpose() == SavePurpose.CLOSE ? SavePurpose.CURRENT : request.purpose(), request.submission(), request.externalOverwrite());
        }
        return null;
    }

    private static Result approveTarget(Context context, SaveRequest request,
                                        DocumentIoCoordinator.Confirmation inspection, SaveQuestion origin) {
        int index = context.indexOf(request.document().id());
        if (index < 0) {
            request.document().subject().io().cancel(inspection);
            return cancelledDialog(context, origin);
        }
        context = context.at(index);
        String conflict = workspaceSaveConflict(context, inspection.physicalResource());
        if (conflict != null) {
            request.document().subject().io().cancel(inspection);
            return approvalFailure(context, request, origin, conflict);
        }
        DocumentIoCoordinator.Transition transition = request.document().subject().io().approve(inspection, request.externalOverwrite());
        if (transition instanceof DocumentIoCoordinator.Ready ready) {
            return pending(new SaveRequest(request.document(), ready.work(),
                origin, request.purpose(), request.submission(), request.externalOverwrite()));
        }
        if (transition instanceof DocumentIoCoordinator.Failed failed) {
            return approvalFailure(context, request, origin, context.services().error(failed.failure()));
        }
        return approvalFailure(context, request, origin, "Save was cancelled. Choose the target again.");
    }

    private static Result approvalFailure(Context context, SaveRequest request, SaveQuestion origin, String message) {
        return result(context, true, saveAsOrigin(origin), context.indexOf(request.document().id()), -1,
            TargetName.none(), Notice.error(message), false, true);
    }

    private static SaveQuestion saveAsOrigin(SaveQuestion modal) {
        return modal.isOverwrite() ? modal.backToTarget() : modal;
    }

    private static SaveQuestion overwriteOrigin(SaveRequest request, SaveQuestion origin) {
        SaveQuestion modal = saveAsOrigin(origin);
        if (modal.isTarget()) return modal;
        return switch (request.purpose()) {
            case CURRENT, SAVE_AS -> SaveQuestion.targetName();
            case QUIT -> SaveQuestion.targetForQuit();
            case CLOSE -> SaveQuestion.targetForClose(origin.closing());
        };
    }

    private static SaveQuestion survivingOrigin(SaveQuestion origin, Owner survivingOwner) {
        if (origin.isCloseConfirm()) return SaveQuestion.none();
        if (!origin.isTarget() && !origin.isOverwrite() && !origin.isEncoding()) return origin;
        return new SaveQuestion(origin.kind(), origin.overwrite(), null,
            origin.continuation() == Continuation.CLOSE ? Continuation.NONE : origin.continuation(),
            origin.format(), survivingOwner);
    }

    private static Result cancelledDialog(Context context, SaveQuestion modal) {
        OverwriteApproval approval = context.overwriteApproval();
        if (approval != null && matchesApproval(context, modal, approval)) {
            approval.request().document().subject().io().cancel(approval.inspection());
        }
        return result(SaveQuestion.none(), Notice.error("The dialog's document view is no longer open"));
    }

    private static Result pending(SaveRequest request) {
        return new Result(true, SaveQuestion.none(), null, null, TargetName.none(),
            Notice.clear(), false, false, request, null);
    }

    private static String workspaceSaveConflict(Context context, DocumentResource target) {
        return context.services().conflict(context.activeDocument().subject(), target);
    }

    private static Result afterSuccessfulSave(Context context, SaveQuestion modal, Notice notice) {
        if (modal.continuation() == Continuation.QUIT) {
            return continueQuit(context, notice, TargetName.clear());
        }
        int closeIndex = modal.continuation() == Continuation.CLOSE ? closeIndex(context, modal) : -1;
        return result(context, true, SaveQuestion.none(), -1, closeIndex, TargetName.clear(),
            notice, false, false);
    }

    public static Result quit(Context context, Choice choice) {
        return switch (choice) {
            case SAVE -> continueQuit(context, Notice.unchanged(), TargetName.none());
            case DISCARD -> result(context, false, SaveQuestion.none(), -1, -1,
                TargetName.none(), Notice.unchanged(), false, false);
            case CANCEL -> result(SaveQuestion.none(), Notice.unchanged());
        };
    }

    /** Detached snapshots retain their save/close priority over editing documents. */
    public static Document nextDetached(List<Document> documents) {
        return documents.stream().filter(document -> document.id() instanceof Presentation && document.dirty()).findFirst().orElse(null);
    }

    private static Result continueQuit(Context context, Notice notice, TargetName filename) {
        var detached = nextDetached(context.documents());
        if (detached != null) {
            int index = context.indexOf(detached.id());
            return context.services().requiresTarget(detached.subject().binding().resource())
                ? prepareSaveAs(context, index, SaveQuestion.targetForQuit()) : saveDirty(context, index, SavePurpose.QUIT);
        }
        // Resolve every required filename before saving named tabs, preserving retry/cancel semantics.
        for (int index = 0; index < context.documents().size(); index++) {
            Document tab = context.documents().get(index);
            if (tab.dirty() && context.services().requiresTarget(tab.subject().binding().resource())) {
                return prepareSaveAs(context, index, SaveQuestion.targetForQuit());
            }
        }
        for (int index = 0; index < context.documents().size(); index++) {
            if (context.documents().get(index).dirty()) {
                return saveDirty(context, index, SavePurpose.QUIT);
            }
        }
        return result(context, false, SaveQuestion.none(), -1, -1, filename,
            notice, false, false);
    }

    public static Result closeDocument(Context context, SaveQuestion modal, Choice choice) {
        int index = closeIndex(context, modal);
        if (!validIndex(context, index) || choice == Choice.CANCEL) {
            return result(SaveQuestion.none(), Notice.unchanged());
        }
        if (choice == Choice.SAVE) {
            if (context.services().requiresTarget(context.documents().get(index).subject().binding().resource())) {
                SaveQuestion saveAs = SaveQuestion.targetForClose(context.documents().get(index).id());
                if (modal.target() != null) saveAs = saveAs.bindTo(modal.target());
                return prepareSaveAs(context, index, saveAs);
            }
            if (context.documents().get(index).dirty()) {
                return saveDirty(context, index, SavePurpose.CLOSE,
                    modal.target() == null ? SaveQuestion.closeConfirm(context.documents().get(index).id()) : modal.withCloseOwner(context.documents().get(index).id()));
            }
        }
        return result(context, true, SaveQuestion.none(), -1, index, TargetName.none(),
            Notice.unchanged(), false, false);
    }

    private static Result prepareSaveAs(Context context, int index, SaveQuestion modal) {
        Document tab = context.documents().get(index);
        String suggestion = suggestFilename(context, index, tab.subject().binding().resource() != null);
        return result(context, true, modal, index, -1, TargetName.setText(suggestion),
            Notice.clear(), false, true);
    }

    private static Result offerUtf8(Context context, int index, SaveQuestion modal, IOException error,
                                    boolean suggestCopy) {
        var filename = suggestCopy
            ? TargetName.setText(
                suggestWritableName(context, index, context.documents().get(index).subject().binding().resource()))
            : TargetName.none();
        return result(context, true, modal.offerUtf8(), index, -1, filename,
            Notice.error(context.services().error(error)), false, false);
    }

    private static String suggestFilename(Context context, int index, boolean writableCopy) {
        return context.services().suggest(context.documents().get(index), writableCopy);
    }

    private static String suggestWritableName(Context context, int index, DocumentResource source) {
        return context.services().suggestCopy(context.documents().get(index), source);
    }

    private static Result saveDirty(Context context, int index, SavePurpose purpose) {
        return saveDirty(context, index, purpose, purpose == SavePurpose.QUIT ? SaveQuestion.quit()
            : SaveQuestion.closeConfirm(context.documents().get(index).id()));
    }

    private static Result saveDirty(Context context, int index, SavePurpose purpose, SaveQuestion retry) {
        Document tab = context.documents().get(index);
        DocumentResource file = tab.subject().binding().resource();
        try {
            if (file == null) {
                throw new IOException("Document has no resource. Use Save As.");
            }
            if (context.services().readOnly(file)) {
                throw new IOException("File is read-only. Use Save As. " + context.services().name(file));
            }
            context.services().prepare(tab);
            return pending(new SaveRequest(tab, tab.subject().io().beginSave(), retry, purpose));
        } catch (IOException error) {
            if (error instanceof DocumentEncodingException) {
                SaveQuestion conversion = purpose == SavePurpose.QUIT ? SaveQuestion.targetForQuit()
                    : SaveQuestion.targetForClose(context.documents().get(index).id());
                if (retry.target() != null) conversion = conversion.bindTo(retry.target());
                return offerUtf8(context, index, conversion, error, true);
            }
            return result(context, true, retry, index, -1, TargetName.none(),
                Notice.error(context.services().error(error)), false, false);
        }
    }

    private static boolean validIndex(Context context, int index) {
        return index >= 0 && index < context.documents().size();
    }

    private static int closeIndex(Context context, SaveQuestion modal) {
        return context.indexOf(modal.target() == null ? modal.closing() : modal.target());
    }

    private static void rememberSavedResource(Context context, Document tab, DocumentResource file) {
        context.services().remember(tab, context.services().name(file), Remember.SAVED);
    }

    private static Result result(SaveQuestion modal, Notice notice) {
        return new Result(true, modal, null, null, TargetName.none(), notice, false, false, null, null);
    }
}
