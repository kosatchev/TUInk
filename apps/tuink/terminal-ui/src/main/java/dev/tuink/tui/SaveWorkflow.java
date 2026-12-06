package dev.tuink.tui;

import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.storage.jvm.JvmFileAdvisory;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.DocumentEncodingException;
import dev.tuink.core.TabSession;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.ConfirmChoice;
import dev.tuink.tui.flow.DocumentSaveFormat;
import dev.tuink.tui.flow.SaveAsSuggestionStore;
import dev.tuink.tui.flow.SaveContinuation;
import dev.tuink.tui.flow.SaveTargetSuggester;
import dev.tuink.tui.flow.UiModalState;
import dev.tuink.tui.flow.UiModalMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.workbench.save.SaveQuestion;
import dev.tuink.workbench.save.DocumentSaveWorkflow;
import dev.tuiframe.explorer.file.PathLabels;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** TUI adaptation of shared save decisions: filename drafts, resource advice and modal presentation. */
final class SaveWorkflow {
    private SaveWorkflow() {}

    @FunctionalInterface interface PrepareSave {
        PrepareSave NONE = document -> {};
        void prepare(TuiDocumentSession document) throws IOException;
    }

    record Context(List<TuiDocumentSession> documents, int activeTabIndex, SaveAsSuggestionStore suggestions,
                   OverwriteApproval overwriteApproval, java.util.Map<ViewId, WorkspaceSaveConflictPolicy.OpenDocument> openDocuments,
                   PrepareSave prepareSave) {
        Context(List<TuiDocumentSession> documents, int activeTabIndex, SaveAsSuggestionStore suggestions,
                OverwriteApproval overwriteApproval, java.util.Map<ViewId, WorkspaceSaveConflictPolicy.OpenDocument> openDocuments) {
            this(documents, activeTabIndex, suggestions, overwriteApproval, openDocuments, PrepareSave.NONE);
        }
        Context(List<TuiDocumentSession> documents, int activeTabIndex, SaveAsSuggestionStore suggestions,
                OverwriteApproval overwriteApproval) {
            this(documents, activeTabIndex, suggestions, overwriteApproval, java.util.Map.of());
        }
        Context {
            openDocuments = java.util.Map.copyOf(openDocuments);
            java.util.Objects.requireNonNull(prepareSave, "prepareSave");
        }
        Context(List<TuiDocumentSession> documents, int activeTabIndex, SaveAsSuggestionStore suggestions) {
            this(documents, activeTabIndex, suggestions, null);
        }
        TabSession active() { return activeDocument().view(); }
        TuiDocumentSession activeDocument() { return documents.get(activeTabIndex); }
        int indexOf(ViewId viewId) {
            for (int index = 0; index < documents.size(); index++) {
                if (documents.get(index).viewId().equals(viewId)) return index;
            }
            return -1;
        }
        Context at(int index) { return new Context(documents, index, suggestions, overwriteApproval, openDocuments, prepareSave); }
        Context withPrepareSave(PrepareSave prepare) {
            return new Context(documents, activeTabIndex, suggestions, overwriteApproval, openDocuments, prepare);
        }
        WorkspaceSaveConflictPolicy.OpenDocument openDocument(int index) {
            var session = documents.get(index);
            var open = openDocuments.get(session.viewId());
            return open != null ? open : new WorkspaceSaveConflictPolicy.OpenDocument(session.document(), index + 1);
        }
        TuiDocumentSession document(TabSession tab) {
            return documents.stream().filter(document -> document.view() == tab).findFirst().orElseThrow();
        }
    }

    enum NoticeKind { UNCHANGED, CLEAR, SUCCESS, WARNING, ERROR }

    record Notice(NoticeKind kind, String message) {
        static Notice unchanged() { return new Notice(NoticeKind.UNCHANGED, null); }
        static Notice clear() { return new Notice(NoticeKind.CLEAR, null); }
        static Notice success(String text) { return new Notice(NoticeKind.SUCCESS, text); }
        static Notice warning(String text) { return new Notice(NoticeKind.WARNING, text); }
        static Notice error(String text) { return new Notice(NoticeKind.ERROR, text); }
    }

    record Result(boolean running, UiModalState modalState, int activateTabIndex, int closeTabIndex,
                  SaveFlowController.TextInputEffect filename, Notice notice,
                  boolean refreshSavedHighlighter, boolean focusFilename, SaveRequest pendingSave,
                  OverwriteApproval overwriteApproval) {
        Result(boolean running, UiModalState modalState, int activateTabIndex, int closeTabIndex,
               SaveFlowController.TextInputEffect filename, Notice notice,
               boolean refreshSavedHighlighter, boolean focusFilename, SaveRequest pendingSave) {
            this(running, modalState, activateTabIndex, closeTabIndex, filename, notice,
                refreshSavedHighlighter, focusFilename, pendingSave, null);
        }
        Result(boolean running, UiModalState modalState, int activateTabIndex, int closeTabIndex,
               SaveFlowController.TextInputEffect filename, Notice notice,
               boolean refreshSavedHighlighter, boolean focusFilename) {
            this(running, modalState, activateTabIndex, closeTabIndex, filename, notice,
                refreshSavedHighlighter, focusFilename, null);
        }
    }

    enum SavePurpose { CURRENT, SAVE_AS, QUIT, CLOSE_TAB }

    /** Captured owner state is inspected first, approved on the owner, then written detached. */
    record SaveSubmission(String filename, long filenameRevision) {}

    record SaveRequest(TuiDocumentSession session, DocumentIoCoordinator.Work operation, UiModalState origin, SavePurpose purpose,
                       SaveSubmission submission, boolean externalOverwrite) {
        SaveRequest(TuiDocumentSession session, DocumentIoCoordinator.Work operation, UiModalState origin, SavePurpose purpose) {
            this(session, operation, origin, purpose, null, false);
        }

        SaveRequest(TuiDocumentSession session, DocumentIoCoordinator.Work operation, UiModalState origin, SavePurpose purpose, SaveSubmission submission) {
            this(session, operation, origin, purpose, submission, false);
        }

        TabSession tab() { return session.view(); }

        SaveRequest inspectExternalOverwrite() throws IOException {
            var work = session.document().io().beginSaveAs(operation.resource(), SaveDisposition.REPLACE_EXISTING,
                origin.saveFormat() == DocumentSaveFormat.UTF8);
            return new SaveRequest(session, work, origin, purpose, submission, true);
        }

        boolean inspecting() { return operation.kind() == DocumentIoCoordinator.WorkKind.INSPECT; }

        SaveRequest submitted(String filename, long revision) {
            return new SaveRequest(session, operation, origin, purpose, new SaveSubmission(filename, revision), externalOverwrite);
        }

        DocumentIoCoordinator.Completion perform() throws IOException {
            if (inspecting()) {
                Path target = JvmDocumentStorage.pathOf(operation.resource());
                if (SaveTargetPolicy.isReadOnlyFile(target)) throw new DocumentSaveWorkflow.ReadOnlyTarget(operation.resource(), "target is read-only: " + target + ". Choose another name.");
            }
            return operation.perform();
        }

        DocumentIoCoordinator.Transition accept(DocumentIoCoordinator.Completion completion, IOException failure) {
            DocumentIoCoordinator io = session.document().io();
            return failure == null ? io.accept(operation, completion) : io.reject(operation, failure);
        }
    }

    record OverwriteApproval(SaveRequest request, DocumentIoCoordinator.Confirmation inspection) {}

    static SaveFlowController.TextInputEffect initialFilename(Context context, EditorActionController.SaveAsPreset preset) {
        if (preset == EditorActionController.SaveAsPreset.NONE) return SaveFlowController.TextInputEffect.none();
        return SaveFlowController.TextInputEffect.setText(suggestFilename(context, context.activeTabIndex(),
            preset == EditorActionController.SaveAsPreset.SUGGESTED_FROM_CURRENT));
    }

    static Result saveCurrent(Context context) {
        return adapt(context, DocumentSaveWorkflow.saveCurrent(shared(context)));
    }

    static Result saveAsInput(Context context, TuinkCommand command, UiModalState modal, String draft) {
        int target = modal.targetViewId() == null ? context.activeTabIndex() : context.indexOf(modal.targetViewId());
        if (target < 0) {
            var approval = context.overwriteApproval();
            if (approval != null && approval.request().session().viewId().equals(modal.targetViewId()))
                approval.request().session().document().io().cancel(approval.inspection());
            return new Result(true, UiModalState.none(), -1, -1, SaveFlowController.TextInputEffect.none(),
                Notice.error("The dialog's document view is no longer open"), false, false);
        }
        context = context.at(target);
        context.suggestions().rememberInput(context.active(), draft);
        var input = SaveFlowController.handleSaveAsInput(command, modal, draft);
        if (input.saveNowPath() != null)
            return adapt(context, DocumentSaveWorkflow.saveAs(shared(context), question(context, modal),
                JvmDocumentStorage.resource(input.saveNowPath()), SaveDisposition.REPLACE_EXISTING));
        var notice = input.errorMessage() != null ? Notice.error(input.errorMessage())
            : input.clearNotification() ? Notice.clear() : Notice.unchanged();
        return new Result(true, input.modalState(), -1, -1, input.textInputEffect(), notice, false, input.errorMessage() != null);
    }

    static Result overwrite(Context context, UiModalState modal, ConfirmChoice choice) {
        return adapt(context, DocumentSaveWorkflow.overwrite(shared(context), question(context, modal),
            DocumentSaveWorkflow.Choice.valueOf(choice.name())));
    }

    static Result encodingChoice(UiModalState modal, ConfirmChoice choice) {
        var decision = DocumentSaveWorkflow.encodingChoice(SaveQuestion.targetName().offerUtf8(),
            DocumentSaveWorkflow.Choice.valueOf(choice.name()));
        return new Result(true, decision.question().isTarget() ? modal.utf8SaveAs() : UiModalState.none(), -1, -1,
            SaveFlowController.TextInputEffect.none(), Notice.clear(), false, decision.requestTarget());
    }

    static Result complete(Context context, SaveRequest request, DocumentIoCoordinator.Completion completion, IOException failure) {
        return complete(context, request, request.accept(completion, failure));
    }

    static Result complete(Context context, SaveRequest request, DocumentIoCoordinator.Transition transition) {
        return adapt(context, DocumentSaveWorkflow.complete(shared(context), shared(context, request), transition));
    }

    static Result quit(Context context, ConfirmChoice choice) {
        return adapt(context, DocumentSaveWorkflow.quit(shared(context),
            DocumentSaveWorkflow.Choice.valueOf(choice.name())));
    }

    static Result closeTab(Context context, UiModalState modal, ConfirmChoice choice) {
        return adapt(context, DocumentSaveWorkflow.closeDocument(shared(context), question(context, modal),
            DocumentSaveWorkflow.Choice.valueOf(choice.name())));
    }

    static <R, O> void closeProgress(dev.tuink.workbench.save.SaveCloseWorkflow<R, O> closing, R recipient,
        Result result, Context context) {
        var decision = new DocumentSaveWorkflow.Result(result.running(), question(context, result.modalState()), null, null,
            DocumentSaveWorkflow.TargetName.none(), new DocumentSaveWorkflow.Notice(DocumentSaveWorkflow.NoticeKind.UNCHANGED, null),
            false, false, result.pendingSave() == null ? null : shared(context, result.pendingSave()), null);
        closing.saveProgress(recipient, decision);
    }

    private static DocumentSaveWorkflow.Document shared(TuiDocumentSession source) {
        return new DocumentSaveWorkflow.Document(new DocumentSaveWorkflow.View(source.viewId()),
            source.document());
    }

    private static DocumentSaveWorkflow.Context shared(Context context) {
        var services = new DocumentSaveWorkflow.Services() {
            private TuiDocumentSession source(DocumentSaveWorkflow.Document document) {
                return context.documents().get(index(context, document.id()));
            }
            public void prepare(DocumentSaveWorkflow.Document document) throws IOException {
                context.prepareSave().prepare(source(document));
            }
            public boolean requiresTarget(DocumentResource resource) { return SaveTargetPolicy.requiresSaveAs(JvmDocumentStorage.pathOf(resource)); }
            public boolean readOnly(DocumentResource resource) { return SaveTargetPolicy.isReadOnlyFile(JvmDocumentStorage.pathOf(resource)); }
            public String conflict(dev.tuink.editor.session.document.DocumentSaveSubject saving, DocumentResource target) {
                var documents = new java.util.ArrayList<WorkspaceSaveConflictPolicy.OpenDocument>();
                for (int index = 0; index < context.documents().size(); index++)
                    documents.add(context.openDocument(index));
                return WorkspaceSaveConflictPolicy.conflict(documents, saving, JvmDocumentStorage.pathOf(target));
            }
            public String suggest(DocumentSaveWorkflow.Document document, boolean writableCopy) {
                return suggestFilename(context, index(context, document.id()), writableCopy);
            }
            public String suggestCopy(DocumentSaveWorkflow.Document document, DocumentResource source) {
                return suggestWritableName(context, index(context, document.id()), JvmDocumentStorage.pathOf(source));
            }
            public void remember(DocumentSaveWorkflow.Document document, String name,
                DocumentSaveWorkflow.Remember kind) {
                if (kind == DocumentSaveWorkflow.Remember.GENERATED)
                    context.suggestions().rememberGenerated(source(document).view(), name);
                else context.suggestions().rememberDraft(source(document).view(), name);
            }
            public String name(DocumentResource resource) { return PathLabels.full(JvmDocumentStorage.pathOf(resource).toAbsolutePath()); }
            public String error(IOException failure) { return SaveTargetPolicy.saveErrorMessage(failure); }
            public String saved(dev.tuink.editor.session.document.DocumentSaveSubject document) {
                return SaveTargetPolicy.savedMessage(context.documents().stream().filter(source -> source.document() == document)
                    .findFirst().orElseThrow().view().state());
            }
        };
        var approval = context.overwriteApproval();
        return new DocumentSaveWorkflow.Context(context.documents().stream().map(SaveWorkflow::shared).toList(),
            context.activeTabIndex(), services, approval == null ? null
                : new DocumentSaveWorkflow.OverwriteApproval(shared(context, approval.request()), approval.inspection()));
    }

    private static DocumentSaveWorkflow.SaveRequest shared(Context context, SaveRequest request) {
        return new DocumentSaveWorkflow.SaveRequest(shared(request.session()), request.operation(), question(context, request.origin(), new DocumentSaveWorkflow.View(request.session().viewId())),
            DocumentSaveWorkflow.SavePurpose.valueOf(request.purpose() == SavePurpose.CLOSE_TAB ? "CLOSE" : request.purpose().name()),
            request.submission() == null ? null : new DocumentSaveWorkflow.SaveSubmission(request.submission().filename(), request.submission().filenameRevision()),
            request.externalOverwrite());
    }

    private static SaveQuestion question(Context context, UiModalState modal) { return question(context, modal, null); }

    private static SaveQuestion question(Context context, UiModalState modal, DocumentSaveWorkflow.Owner capturedClose) {
        var kind = modal.isSaveAs() ? SaveQuestion.Kind.TARGET : modal.isSaveOverwriteConfirm() ? SaveQuestion.Kind.OVERWRITE
            : modal.isSaveUtf8Confirm() ? SaveQuestion.Kind.ENCODING : modal.isQuitConfirm() ? SaveQuestion.Kind.QUIT
            : modal.isCloseTabConfirm() ? SaveQuestion.Kind.CLOSE : SaveQuestion.Kind.NONE;
        var continuation = modal.saveContinuation() == SaveContinuation.CLOSE_TAB ? SaveQuestion.Continuation.CLOSE
            : SaveQuestion.Continuation.valueOf(modal.saveContinuation().name());
        var closing = capturedClose != null ? capturedClose : modal.targetViewId() != null
            ? new DocumentSaveWorkflow.View(modal.targetViewId())
            : modal.pendingCloseTabIndex() >= 0 && modal.pendingCloseTabIndex() < context.documents().size()
                ? new DocumentSaveWorkflow.View(context.documents().get(modal.pendingCloseTabIndex()).viewId()) : null;
        return new SaveQuestion(kind, modal.pendingOverwritePath() == null ? null : JvmDocumentStorage.resource(modal.pendingOverwritePath()),
            kind == SaveQuestion.Kind.CLOSE || continuation == SaveQuestion.Continuation.CLOSE ? closing : null,
            continuation, SaveQuestion.Format.valueOf(modal.saveFormat().name()), modal.targetViewId() == null ? null
                : new DocumentSaveWorkflow.View(modal.targetViewId()));
    }

    private static UiModalState modal(Context context, SaveQuestion question) {
        var mode = switch (question.kind()) {
            case NONE -> UiModalMode.NONE;
            case TARGET -> UiModalMode.SAVE_AS;
            case OVERWRITE -> UiModalMode.SAVE_OVERWRITE_CONFIRM;
            case ENCODING -> UiModalMode.SAVE_UTF8_CONFIRM;
            case QUIT -> UiModalMode.QUIT_CONFIRM;
            case CLOSE -> UiModalMode.CLOSE_TAB_CONFIRM;
        };
        var continuation = question.continuation() == SaveQuestion.Continuation.CLOSE ? SaveContinuation.CLOSE_TAB
            : SaveContinuation.valueOf(question.continuation().name());
        return new UiModalState(mode, JvmDocumentStorage.pathOf(question.overwrite()), index(context, question.closing()),
            continuation, DocumentSaveFormat.valueOf(question.format().name()), null,
            question.target() == null ? null : ((DocumentSaveWorkflow.View) question.target()).id());
    }

    private static int index(Context context, DocumentSaveWorkflow.Owner owner) {
        return owner instanceof DocumentSaveWorkflow.View view ? context.indexOf(view.id()) : -1;
    }

    private static SaveRequest adapt(Context context, DocumentSaveWorkflow.SaveRequest request) {
        if (request == null) return null;
        var source = context.documents().get(index(context, request.document().id()));
        return new SaveRequest(source, request.operation(), modal(context, request.origin()),
            request.purpose() == DocumentSaveWorkflow.SavePurpose.CLOSE ? SavePurpose.CLOSE_TAB : SavePurpose.valueOf(request.purpose().name()),
            request.submission() == null ? null : new SaveSubmission(request.submission().filename(), request.submission().filenameRevision()), request.externalOverwrite());
    }

    private static OverwriteApproval adaptApproval(Context context, DocumentSaveWorkflow.OverwriteApproval approval) {
        var retained = context.overwriteApproval();
        if (retained != null && retained.inspection() == approval.inspection()) return retained;
        return new OverwriteApproval(adapt(context, approval.request()), approval.inspection());
    }

    private static Result adapt(Context context, DocumentSaveWorkflow.Result result) {
        var approval = result.overwriteApproval();
        return new Result(result.running(), modal(context, result.question()), index(context, result.activate()), index(context, result.close()),
            new SaveFlowController.TextInputEffect(SaveFlowController.TextInputEffectKind.valueOf(result.filename().kind().name()), result.filename().text()),
            new Notice(NoticeKind.valueOf(result.notice().kind().name()), result.notice().message()), result.resourceChanged(), result.requestTarget(),
            adapt(context, result.pendingSave()), approval == null ? null : adaptApproval(context, approval));
    }

    private static String suggestFilename(Context context, int index, boolean writableCopy) {
        TabSession tab = context.documents().get(index).view();
        Path file = JvmDocumentStorage.pathOf(tab.state().getCurrentResource());
        return context.suggestions().suggestionFor(tab, () -> {
            if (writableCopy) {
                return suggestWritableName(context, index, file);
            }
            if (file != null) {
                return PathLabels.full(file.toAbsolutePath());
            }
            Path preferred = Path.of("").toAbsolutePath().resolve(SaveTargetPolicy.DEFAULT_FILE_NAME);
            return PathLabels.full(SaveTargetSuggester.firstAvailable(preferred,
                target -> occupied(context, index, target)));
        }, draft -> !writableCopy || SaveTargetPolicy.isSuitableDraft(draft));
    }

    private static String suggestWritableName(Context context, int index, Path source) {
        return SaveTargetPolicy.suggestWritableName(source, target -> occupied(context, index, target));
    }

    private static boolean occupied(Context context, int index, Path target) {
        if (JvmFileAdvisory.exists(target)) {
            return true;
        }
        for (int other = 0; other < context.documents().size(); other++)
            if (other != index && context.openDocument(other).matches(target)) return true;
        return false;
    }

}
