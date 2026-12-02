package dev.tuink.tui;

import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.DocumentEncodingException;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.ConfirmChoice;
import dev.tuink.tui.flow.DocumentSaveFormat;
import dev.tuink.tui.flow.UiModalState;
import dev.tuink.workbench.save.DocumentSaveWorkflow;
import dev.tuink.workbench.save.SaveQuestion;
import dev.tuink.tui.ui.NotificationPresentation;
import dev.tuiframe.explorer.file.PathLabels;
import dev.tuiframe.text.TerminalPlainText;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Save UI transitions for closed source snapshots; no editing session or view is manufactured. */
final class SnapshotSaveWorkflow {
    private SnapshotSaveWorkflow() { }

    record Owner(PresentationId presentationId, long generation, FrozenDocumentSession subject) {
        Owner {
            Objects.requireNonNull(presentationId, "presentationId");
            Objects.requireNonNull(subject, "subject");
            if (generation < 0) throw new IllegalArgumentException("Generation must be nonnegative");
        }
    }

    record Context(Owner owner, List<WorkspaceSaveConflictPolicy.OpenDocument> openDocuments,
                   OverwriteApproval overwriteApproval) {
        Context { Objects.requireNonNull(owner, "owner"); openDocuments = List.copyOf(openDocuments); }
        Context(Owner owner, List<WorkspaceSaveConflictPolicy.OpenDocument> openDocuments) { this(owner, openDocuments, null); }
    }

    enum SavePurpose { CURRENT, SAVE_AS }

    record Request(Owner owner, DocumentIoCoordinator.Work operation, UiModalState origin, SavePurpose purpose,
                   SaveWorkflow.SaveSubmission submission, boolean externalOverwrite) {
        Request {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(purpose, "purpose");
        }
        Request(Owner owner, DocumentIoCoordinator.Work operation, UiModalState origin, SavePurpose purpose) {
            this(owner, operation, origin, purpose, null, false);
        }
        Request(Owner owner, DocumentIoCoordinator.Work operation, UiModalState origin, SavePurpose purpose, SaveWorkflow.SaveSubmission submission) {
            this(owner, operation, origin, purpose, submission, false);
        }
        Request inspectExternalOverwrite() throws IOException {
            var work = owner.subject().io().beginSaveAs(operation.resource(), SaveDisposition.REPLACE_EXISTING,
                origin.saveFormat() == DocumentSaveFormat.UTF8);
            return new Request(owner, work, origin, purpose, submission, true);
        }
        boolean inspecting() { return operation.kind() == DocumentIoCoordinator.WorkKind.INSPECT; }
        Request submitted(String filename, long revision) {
            return new Request(owner, operation, origin, purpose, new SaveWorkflow.SaveSubmission(filename, revision), externalOverwrite);
        }
        DocumentIoCoordinator.Completion perform() throws IOException {
            if (inspecting()) {
                Path target = filePath(operation.resource());
                if (target != null && SaveTargetPolicy.isReadOnlyFile(target)) {
                    throw new AccessDeniedException(target.toString(), null, "target is read-only; choose another name");
                }
            }
            return operation.perform();
        }
        DocumentIoCoordinator.Transition accept(DocumentIoCoordinator.Completion completion, IOException failure) {
            var io = owner.subject().io();
            return failure == null ? io.accept(operation, completion) : io.reject(operation, failure);
        }
    }

    record OverwriteApproval(Request request, DocumentIoCoordinator.Confirmation inspection) { }

    record Result(UiModalState modalState, SaveFlowController.TextInputEffect filename, SaveWorkflow.Notice notice,
                  boolean focusFilename, Request pendingSave, OverwriteApproval overwriteApproval, boolean saved,
                  DocumentIoCoordinator.FailureKind failureKind) {
        boolean uncertain() {
            return failureKind == DocumentIoCoordinator.FailureKind.UNKNOWN
                || failureKind == DocumentIoCoordinator.FailureKind.CONFIRMED_NOT_PUBLISHED;
        }
    }

    static Result openSaveAs(Context context) { return openSaveAs(context, ""); }

    static Result openSaveAs(Context context, String draft) {
        return result(UiModalState.saveAs(), SaveFlowController.TextInputEffect.setText(
            draft == null || draft.isEmpty() ? initialFilename(context.owner()) : draft), SaveWorkflow.Notice.clear(), true);
    }

    static Result saveCurrent(Context context) {
        String conflict = conflict(context, filePath(context.owner().subject().binding().resource()));
        if (conflict != null) return result(UiModalState.none(), SaveWorkflow.Notice.error(conflict));
        if (context.owner().subject().io().busy()) return busy(UiModalState.none());
        return adapt(context, DocumentSaveWorkflow.saveCurrent(shared(context)), null);
    }

    static Result saveAsInput(Context context, TuinkCommand command, UiModalState modal, String draft) {
        var input = SaveFlowController.handleSaveAsInput(command, modal, draft);
        if (input.saveNowPath() != null) {
            if (context.owner().subject().io().busy()) return busy(modal);
            return adapt(context, DocumentSaveWorkflow.saveAs(shared(context), question(modal),
                JvmDocumentStorage.resource(input.saveNowPath()), SaveDisposition.REPLACE_EXISTING), null);
        }
        var notice = input.errorMessage() != null ? SaveWorkflow.Notice.error(input.errorMessage())
            : input.clearNotification() ? SaveWorkflow.Notice.clear() : SaveWorkflow.Notice.unchanged();
        return result(input.modalState(), input.textInputEffect(), notice, input.errorMessage() != null);
    }

    static Result overwrite(Context context, UiModalState modal, ConfirmChoice choice) {
        var approval = context.overwriteApproval();
        if (approval == null || !matches(context, approval.request())
            || !Objects.equals(modal.pendingOverwritePath(), filePath(approval.inspection().requestedResource())))
            return result(UiModalState.saveAs(), SaveWorkflow.Notice.error("Save target was not inspected. Choose the target again."), true);
        return adapt(context, DocumentSaveWorkflow.overwrite(shared(context), question(modal),
            DocumentSaveWorkflow.Choice.valueOf(choice.name())), null);
    }

    static Result encodingChoice(UiModalState modal, ConfirmChoice choice) {
        var decision = DocumentSaveWorkflow.encodingChoice(question(modal), DocumentSaveWorkflow.Choice.valueOf(choice.name()));
        return result(modal(decision.question()), SaveFlowController.TextInputEffect.none(), SaveWorkflow.Notice.clear(), decision.requestTarget());
    }

    static Result complete(Context context, Request request, DocumentIoCoordinator.Completion completion, IOException failure) {
        return complete(context, request, request.accept(completion, failure));
    }

    static Result complete(Context context, Request request, DocumentIoCoordinator.Transition transition) {
        if (!matches(context, request)) {
            if (transition instanceof DocumentIoCoordinator.Approval approval) request.owner().subject().io().cancel(approval.confirmation());
            return result(UiModalState.none(), SaveWorkflow.Notice.unchanged());
        }
        if (transition instanceof DocumentIoCoordinator.Approval approval
            && (approval.confirmation().requiresOverwriteConfirmation() || request.externalOverwrite())
            && filePath(approval.confirmation().requestedResource()) == null) {
            request.owner().subject().io().cancel(approval.confirmation());
            return result(saveAsOrigin(request.origin()), SaveWorkflow.Notice.error(
                "This provider requires its own overwrite approval. Choose a local file with Save As."), true);
        }
        return adapt(context, DocumentSaveWorkflow.complete(shared(context), shared(request), transition), transition);
    }

    static boolean matches(Context context, Request request) { return context.owner().equals(request.owner()); }

    private static DocumentSaveWorkflow.Document shared(Owner owner) {
        return new DocumentSaveWorkflow.Document(new DocumentSaveWorkflow.Presentation(owner.presentationId()),
            owner.subject());
    }
    private static DocumentSaveWorkflow.Context shared(Context context) {
        var owner = context.owner();
        var services = new DocumentSaveWorkflow.Services() {
            public void prepare(DocumentSaveWorkflow.Document document) { }
            public boolean requiresTarget(DocumentResource resource) { return resource == null; }
            public boolean readOnly(DocumentResource resource) {
                Path path = filePath(resource); return path != null && SaveTargetPolicy.isReadOnlyFile(path);
            }
            public String conflict(dev.tuink.editor.session.document.DocumentSaveSubject saving, DocumentResource resource) {
                return SnapshotSaveWorkflow.conflict(context, filePath(resource));
            }
            public String suggest(DocumentSaveWorkflow.Document document, boolean writableCopy) { return initialFilename(owner); }
            public String suggestCopy(DocumentSaveWorkflow.Document document, DocumentResource source) { return initialFilename(owner); }
            public void remember(DocumentSaveWorkflow.Document document, String name, DocumentSaveWorkflow.Remember kind) { }
            public String name(DocumentResource resource) { return resource.displayName(); }
            public String error(IOException failure) { return SaveTargetPolicy.saveErrorMessage(failure); }
            public String saved(dev.tuink.editor.session.document.DocumentSaveSubject document) {
                Path target = filePath(document.binding().resource());
                String name = target == null ? TerminalPlainText.singleLine(document.binding().resource().displayName()) : NotificationPresentation.path(target);
                return "Saved " + name + " [" + document.metadata().charset().name() + "]";
            }
        };
        var approval = context.overwriteApproval();
        return new DocumentSaveWorkflow.Context(List.of(shared(owner)), 0, services, approval == null ? null
            : new DocumentSaveWorkflow.OverwriteApproval(shared(approval.request()), approval.inspection()));
    }
    private static DocumentSaveWorkflow.SaveRequest shared(Request request) {
        return new DocumentSaveWorkflow.SaveRequest(shared(request.owner()), request.operation(), question(request.origin()),
            DocumentSaveWorkflow.SavePurpose.valueOf(request.purpose().name()), request.submission() == null ? null
                : new DocumentSaveWorkflow.SaveSubmission(request.submission().filename(), request.submission().filenameRevision()), request.externalOverwrite());
    }
    private static SaveQuestion question(UiModalState modal) {
        var question = modal.isSaveAs() ? SaveQuestion.targetName() : modal.isSaveUtf8Confirm() ? SaveQuestion.targetName().offerUtf8()
            : modal.isSaveOverwriteConfirm() ? SaveQuestion.targetName().confirmOverwrite(JvmDocumentStorage.resource(modal.pendingOverwritePath())) : SaveQuestion.none();
        return modal.saveFormat() == DocumentSaveFormat.UTF8 && !question.isNone()
            ? new SaveQuestion(question.kind(), question.overwrite(), null, SaveQuestion.Continuation.NONE, SaveQuestion.Format.UTF8, null) : question;
    }
    private static UiModalState modal(SaveQuestion question) {
        var modal = question.isTarget() ? UiModalState.saveAs() : question.isEncoding() ? UiModalState.saveAs().offerUtf8()
            : question.isOverwrite() ? UiModalState.saveAs().confirmOverwrite(filePath(question.overwrite())) : UiModalState.none();
        if (question.format() == SaveQuestion.Format.UTF8 && !modal.isNone())
            return new UiModalState(modal.mode(), modal.pendingOverwritePath(), -1, modal.saveContinuation(), DocumentSaveFormat.UTF8, null);
        return modal;
    }
    private static Request adapt(Context context, DocumentSaveWorkflow.SaveRequest request) {
        return request == null ? null : new Request(context.owner(), request.operation(), modal(request.origin()), SavePurpose.valueOf(request.purpose().name()),
            request.submission() == null ? null : new SaveWorkflow.SaveSubmission(request.submission().filename(), request.submission().filenameRevision()), request.externalOverwrite());
    }
    private static Result adapt(Context context, DocumentSaveWorkflow.Result decision, DocumentIoCoordinator.Transition transition) {
        var approval = decision.overwriteApproval();
        return new Result(modal(decision.question()),
            new SaveFlowController.TextInputEffect(SaveFlowController.TextInputEffectKind.valueOf(decision.filename().kind().name()), decision.filename().text()),
            new SaveWorkflow.Notice(SaveWorkflow.NoticeKind.valueOf(decision.notice().kind().name()), decision.notice().message()), decision.requestTarget(),
            adapt(context, decision.pendingSave()), approval == null ? null : new OverwriteApproval(adapt(context, approval.request()), approval.inspection()),
            transition instanceof DocumentIoCoordinator.Saved,
            transition instanceof DocumentIoCoordinator.Failed failed ? failed.kind() : null);
    }

    private static String conflict(Context context, Path target) {
        return WorkspaceSaveConflictPolicy.conflict(context.openDocuments(), context.owner().subject(), target);
    }

    private static String initialFilename(Owner owner) {
        DocumentResource resource = owner.subject().binding().resource();
        if (resource == null) return "untitled.md";
        Path target = filePath(resource);
        if (target != null) return PathLabels.full(target);
        String hint = resource.nameHint();
        return hint == null || hint.isBlank() ? "untitled.md" : TerminalPlainText.singleLine(hint);
    }

    /** A provider-backed handle stays bound even when it has no JVM filesystem path. */
    private static Path filePath(DocumentResource resource) {
        return resource != null && resource.storage() instanceof JvmDocumentStorage ? JvmDocumentStorage.pathOf(resource) : null;
    }

    private static UiModalState saveAsOrigin(UiModalState modal) { return modal.isSaveOverwriteConfirm() ? modal.backToSaveAs() : modal; }
    private static Result busy(UiModalState modal) { return result(modal, SaveWorkflow.Notice.error("A save operation is already in progress"), modal.isSaveAs()); }
    private static Result pending(Request request) {
        return new Result(UiModalState.none(), SaveFlowController.TextInputEffect.none(), SaveWorkflow.Notice.clear(),
            false, request, null, false, null);
    }
    private static Result result(UiModalState modal, SaveWorkflow.Notice notice) { return result(modal, notice, false); }
    private static Result result(UiModalState modal, SaveWorkflow.Notice notice, boolean focus) {
        return result(modal, SaveFlowController.TextInputEffect.none(), notice, focus);
    }
    private static Result result(UiModalState modal, SaveFlowController.TextInputEffect filename, SaveWorkflow.Notice notice, boolean focus) {
        return new Result(modal, filename, notice, focus, null, null, false, null);
    }
}
