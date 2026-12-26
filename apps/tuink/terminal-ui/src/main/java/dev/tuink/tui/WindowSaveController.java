package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import dev.tuink.workbench.concurrent.DocumentIoController;
import static dev.tuink.tui.WindowUiController.globalModal;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.application.ApplicationCloseWorkflow;
import dev.tuink.workbench.save.SaveCloseWorkflow;
import dev.tuink.workbench.save.DocumentSaveWorkflow;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.ConfirmChoice;
import dev.tuink.tui.flow.SaveAsSuggestionStore;
import dev.tuink.tui.flow.SaveContinuation;
import dev.tuink.tui.flow.UiModalState;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Owns save attempts and their close/quit continuations, including late receipts. */
final class WindowSaveController {
    interface Host {
        boolean disposed();
        boolean menuOpen();
        boolean confirmOnClose();
        boolean dirtySources();
        boolean unsavedRemoval(DocumentId document);
        boolean externalNotice(DocumentId document);
        boolean gitBusy();
        void stopGit();
        void activateSource(int index);
        void activatePresentation(int index);
        void closeSource(ViewId view);
        void closePreview(PresentationId presentation);
        void cancelPreparations();
        void onOwner(Runnable action);
        void saved(DocumentIoCoordinator.Saved saved);
        void saveFailed(DocumentSaveSubject subject);
        void snapshotFailed();
        GitAutoStage autoStage(DocumentSaveSubject subject);
        void autoStaged();
        void saveStopped(DocumentId document);
        void cancelGitSave(ViewId view);
        void refreshHighlighter(DocumentId document);
        void clearSaveAsPlacement();
        void invalidate();
    }

    private final TerminalEditorApp.SessionContext sessionContext;
    private final List<TerminalEditorApp.EditorTab> tabs;
    private final WindowUiController windowUi;
    private final DocumentIoController documentIo;
    private final SnapshotSaveController snapshotSaves;
    private final SaveAsSuggestionStore saveAsSuggestions;
    private final NotesSavePolicy notesSave;
    private final Host host;
    private SaveWorkflow.SaveRequest pendingSave;
    private record SaveUiAttempt(SaveWorkflow.SaveRequest request, UiRecipient recipient, long noticeRevision,
                                 GitAutoStage autoStage) {}
    private SaveUiAttempt pendingSaveUi;
    private final SaveCloseWorkflow<UiRecipient, DocumentIoController.Operation> closing = new SaveCloseWorkflow<>();
    private UiRecipient pendingGitQuit;
    private record SnapshotClose(PresentationId presentation, FrozenDocumentSession subject, boolean quit) {}
    private final Map<PresentationId, SnapshotClose> snapshotCloses = new HashMap<>();

    WindowSaveController(TerminalEditorApp.SessionContext sessionContext, WindowUiController windowUi,
        DocumentIoController documentIo, SnapshotSaveController snapshotSaves,
        SaveAsSuggestionStore saveAsSuggestions, NotesSavePolicy notesSave, Host host) {
        this.sessionContext = Objects.requireNonNull(sessionContext);
        this.tabs = sessionContext.tabs();
        this.windowUi = Objects.requireNonNull(windowUi);
        this.documentIo = Objects.requireNonNull(documentIo);
        this.snapshotSaves = Objects.requireNonNull(snapshotSaves);
        this.saveAsSuggestions = Objects.requireNonNull(saveAsSuggestions);
        this.notesSave = Objects.requireNonNull(notesSave);
        this.host = Objects.requireNonNull(host);
    }

    boolean running() { return closing.running(); }
    void cancelQuit() { closing.cancel(); }

    void preparationCancelled() {
        if (pendingSave == null && closing.state().phase() == ApplicationCloseWorkflow.Phase.SAVING) cancelQuit();
    }

    void gitSettled() {
        if (pendingGitQuit != null && !host.gitBusy()) {
            var recipient = pendingGitQuit;
            pendingGitQuit = null;
            requestWindowClose(recipient);
        }
    }

    boolean cancelGitQuit() {
        if (pendingGitQuit == null) return false;
        pendingGitQuit = null;
        notice().info("Quit cancelled; Git result is still being checked");
        return true;
    }

    boolean autoStageSaving() {
        return pendingSaveUi != null && pendingSaveUi.autoStage() != null || snapshotSaves.autoStageSaving();
    }

    boolean retains(DocumentSaveSubject subject) {
        return snapshotCloses.values().stream().anyMatch(close -> close.subject() == subject);
    }

    boolean hasSnapshotClose(PresentationId presentation) { return snapshotCloses.containsKey(presentation); }
    void forgetSnapshotClose(PresentationId presentation) { snapshotCloses.remove(presentation); }

    boolean requestSnapshotClose(PreviewTab preview) {
        if (!host.confirmOnClose() || !unsavedSnapshot(preview)
            || sessionContext.presentations().stream().anyMatch(other -> other != preview
                && Objects.equals(TerminalEditorApp.documentId(other), TerminalEditorApp.documentId(preview)))) return false;
        host.activatePresentation(sessionContext.presentations().indexOf(preview));
        snapshotCloses.put(preview.presentationId(), new SnapshotClose(preview.presentationId(),
            ((DocumentPreview.ClosedSnapshot) preview.source()).subject(), false));
        setModal(UiModalState.closeTabConfirm(0));
        host.invalidate();
        return true;
    }

    void inputSaveAs(TuinkCommand command) { inputSaveAs(currentRecipient(), command); }

    void inputSaveAs(UiRecipient recipient, TuinkCommand command) {
        if (command == TuinkCommand.UI_ESCAPE || command == TuinkCommand.APP_QUIT) cancelPendingSave(recipient.viewId());
        applySaveResult(recipient, SaveWorkflow.saveAsInput(saveContext(recipient), command, modalState(recipient),
            recipient.state().saveAsInput.text()), null);
    }

    void confirmSave(ConfirmChoice choice) { confirmSave(currentRecipient(), choice); }

    void confirmSave(UiRecipient recipient, ConfirmChoice choice) {
        var modal = modalState(recipient);
        if (modal.isSaveUtf8Confirm()) applySaveResult(recipient, SaveWorkflow.encodingChoice(modal, choice), null);
        else if (modal.isSaveOverwriteConfirm())
            applySaveResult(recipient, SaveWorkflow.overwrite(saveContext(recipient), modal, choice), null);
        else if (modal.isCloseTabConfirm())
            applySaveResult(recipient, SaveWorkflow.closeTab(saveContext(recipient), modal, choice), null);
    }

    void applyAction(UiRecipient recipient, EditorActionController.Result action) {
        setModal(recipient, action.modalState().bindTo(recipient.viewId()));
        if (action.notificationError() != null) notice(recipient).error(action.notificationError());
        applyFilenameEffect(recipient, SaveWorkflow.initialFilename(saveContext(recipient), action.saveAsPreset()));
        if (action.requestSaveCurrent()) applySaveResult(recipient, SaveWorkflow.saveCurrent(saveContext(recipient)), null);
    }

    void saveSnapshot(PreviewTab preview, TuinkCommand command) {
        if (documentIo.busy()) { notice().info("A file operation is already in progress"); return; }
        if (command == TuinkCommand.DOCUMENT_SAVE_AS) snapshotSaves.openSaveAs(preview);
        else snapshotSaves.saveCurrent(preview);
    }

    void snapshotInput(PreviewTab preview, TuinkCommand command, ConfirmChoice choice) {
        if (hasSnapshotClose(preview.presentationId())
            && (command == TuinkCommand.UI_ESCAPE || command == TuinkCommand.APP_QUIT || choice == ConfirmChoice.CANCEL))
            cancelSnapshotClose(preview.presentationId());
        if (choice != null) snapshotSaves.confirm(preview, choice);
        else if (command != null) snapshotSaves.input(preview, command);
    }

    void chooseQuit(ConfirmChoice choice) {
        applyCloseDecision(closing.choose(switch (choice) {
            case SAVE -> ApplicationCloseWorkflow.Choice.SAVE;
            case DISCARD -> ApplicationCloseWorkflow.Choice.DISCARD;
            case CANCEL -> ApplicationCloseWorkflow.Choice.CANCEL;
        }));
        if (choice != ConfirmChoice.SAVE) applySaveResult(SaveWorkflow.quit(saveContext(), choice));
    }

    /** Stop publication rights before the window disposes the shared worker. */
    void stop() {
        SaveWorkflow.SaveRequest stoppingSave = pendingSave;
        var stoppedSave = stoppingSave == null ? DocumentIoCoordinator.CancelResult.IDLE
            : stoppingSave.session().document().io().stop();
        for (TerminalEditorApp.EditorTab tab : tabs) tab.documentSession().document().io().stop();
        if (stoppingSave != null && stoppedSave == DocumentIoCoordinator.CancelResult.CANCELLED) {
            documentIo.cancelSave();
            pendingSave = null;
            pendingSaveUi = null;
        }
    }

    private UiRecipient currentRecipient() { return windowUi.currentRecipient(); }
    private UiRecipient saveRecipient(ViewId view, UiRecipient.Flow flow) { return windowUi.saveRecipient(view, flow); }
    private boolean current(UiRecipient recipient) { return windowUi.current(recipient); }
    private boolean background(UiRecipient recipient) { return windowUi.background(recipient); }
    private UiModalState modalState(UiRecipient recipient) { return windowUi.modalState(recipient); }
    private TerminalEditorApp.NotificationState notice() { return windowUi.notice(); }
    private TerminalEditorApp.NotificationState notice(UiRecipient recipient) { return windowUi.notice(recipient); }
    private void setModal(UiRecipient recipient, UiModalState modal) { windowUi.setModal(recipient, modal); }
    private void setModal(UiModalState modal) { windowUi.setModal(modal); }
    private int viewIndex(UiRecipient recipient) {
        return recipient.viewId() == null ? -1 : sessionContext.indexOf(recipient.viewId());
    }
    private void afterDocumentIo() { host.invalidate(); }

    private SaveWorkflow.Context saveContext() { return saveContext(currentRecipient()); }

    private SaveWorkflow.Context saveContext(UiRecipient recipient) {
        Map<ViewId, WorkspaceSaveConflictPolicy.OpenDocument> openDocuments = new HashMap<>();
        for (int index = 0; index < sessionContext.presentations().size(); index++) {
            WindowTab presentation = sessionContext.presentations().get(index);
            if (presentation instanceof TerminalEditorApp.EditorTab source)
                openDocuments.put(source.editingViewId(), new WorkspaceSaveConflictPolicy.OpenDocument(source, index + 1));
            else if (presentation instanceof PreviewTab preview && preview.replacesSource()) {
                var view = ((DocumentPreview.LiveSource) preview.source()).viewId();
                openDocuments.put(view, new WorkspaceSaveConflictPolicy.OpenDocument(sessionContext.source(view), index + 1));
            }
        }
        return new SaveWorkflow.Context(tabs.stream().map(TerminalEditorApp.EditorTab::documentSession).toList(),
            viewIndex(recipient), saveAsSuggestions, recipient.state().overwriteApproval, openDocuments).withPrepareSave(notesSave);
    }

    private boolean applyFilenameEffect(UiRecipient recipient, SaveFlowController.TextInputEffect effect) {
        if (!current(recipient)) return false;
        if (UiEffects.filename(recipient.state(), effect)) return true;
        setModal(recipient, UiModalState.none());
        if (!background(recipient)) host.clearSaveAsPlacement();
        if (recipient.flow() == UiRecipient.Flow.WINDOW) closing.cancel();
        recipient.state().saveAsFocusManager.deactivate(TerminalEditorApp.SAVE_AS_SCOPE_ID);
        notice(recipient).error("Not enough memory to open Save As; the filename was not changed");
        return false;
    }

    private void applySaveResult(SaveWorkflow.Result result) { applySaveResult(currentRecipient(), result, null); }

    private void applySaveResult(UiRecipient origin, SaveWorkflow.Result result, DocumentId savedDocumentId) {
        ViewId view = result.modalState().targetViewId();
        if (view == null && result.pendingSave() != null) view = result.pendingSave().session().viewId();
        if (view == null && result.activateTabIndex() >= 0 && result.activateTabIndex() < tabs.size())
            view = tabs.get(result.activateTabIndex()).documentSession().viewId();
        boolean global = origin.flow() == UiRecipient.Flow.WINDOW || globalModal(modalState(origin))
            || result.modalState().saveContinuation() == SaveContinuation.QUIT
            || result.pendingSave() != null && isGlobalSave(result.pendingSave());
        UiRecipient recipient;
        boolean dismissWindow = globalModal(modalState(origin)) && result.modalState().isNone()
            && result.activateTabIndex() < 0 && result.closeTabIndex() < 0 && result.pendingSave() == null
            && result.filename().kind() == SaveFlowController.TextInputEffectKind.NONE;
        if (dismissWindow) recipient = UiRecipient.window(windowUi.globalUi, origin.viewId());
        else if (view == null) recipient = origin;
        else if (global) recipient = saveRecipient(view, UiRecipient.Flow.WINDOW);
        else if (view.equals(origin.viewId()) && origin.scope() == UiRecipient.Scope.PRESENTATION) recipient = origin;
        else recipient = saveRecipient(view, UiRecipient.Flow.LOCAL);
        if (!current(recipient)) {
            if (result.pendingSave() != null) result.pendingSave().session().document().io().cancel(result.pendingSave().operation());
            return;
        }
        applySaveResultOnOwner(recipient, result, savedDocumentId, -1, false);
    }

    private void applySaveResultOnOwner(UiRecipient recipient, SaveWorkflow.Result result, DocumentId savedDocumentId,
        long submittedNoticeRevision, boolean preserveFilename) {
        if (result.refreshSavedHighlighter() && (savedDocumentId != null || viewIndex(recipient) >= 0))
            host.refreshHighlighter(savedDocumentId == null
                ? tabs.get(viewIndex(recipient)).documentSession().document().documentId() : savedDocumentId);
        WindowTab owner = recipient.presentationId() == null ? null : sessionContext.presentation(recipient.presentationId());
        if (result.activateTabIndex() >= 0 && result.activateTabIndex() < tabs.size() && !background(recipient)
            && (recipient.flow() == UiRecipient.Flow.WINDOW || !(owner instanceof PreviewTab))) {
            var target = tabs.get(result.activateTabIndex());
            if (target.uiState().replacingPreview != null)
                host.activatePresentation(sessionContext.presentationIndex(target.documentSession().viewId()));
            else host.activateSource(result.activateTabIndex());
        }
        if (result.closeTabIndex() >= 0)
            host.closeSource(tabs.get(result.closeTabIndex()).documentSession().viewId());
        if (!current(recipient)) return;
        if (!preserveFilename && !applyFilenameEffect(recipient, result.filename())) return;
        UiRecipient noticeOwner = recipient.flow() == UiRecipient.Flow.WINDOW && globalModal(result.modalState())
            ? UiRecipient.window(windowUi.globalUi, recipient.viewId()) : recipient;
        applySaveNotice(noticeOwner, result.notice(), submittedNoticeRevision);
        if (recipient.flow() == UiRecipient.Flow.WINDOW || result.modalState().isQuitConfirm()
            || result.pendingSave() != null && isGlobalSave(result.pendingSave())) {
            SaveWorkflow.closeProgress(closing, recipient, result, saveContext(recipient));
        }
        if (submittedNoticeRevision < 0 || !UiEffects.preserveModal(modalState(recipient), result.modalState(), preserveFilename))
            setModal(recipient, result.modalState().bindTo(recipient.viewId()));
        recipient.state().overwriteApproval = result.overwriteApproval();
        if (result.focusFilename()) UiEffects.focusFilename(recipient.state());
        if (result.pendingSave() != null && !host.disposed())
            startSave(recipient, result.pendingSave(), submittedNoticeRevision);
    }

    private PreviewTab livePreviewOf(DocumentId documentId) {
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab instanceof PreviewTab preview && preview.source() instanceof DocumentPreview.LiveSource live
                && live.documentId().equals(documentId)) return preview;
        }
        return null;
    }

    private void refreshLivePreviewBinding(SaveWorkflow.SaveRequest request) {
        PreviewTab preview = livePreviewOf(request.session().document().documentId());
        if (preview == null) return;
        PreviewTab next = preview.saved();
        sessionContext.updatePreview(next);
        var saved = request.session().document().freezeSource();
        next.uiState().preview.updateBinding(saved.binding(), saved.reopenMode(), next.generation());
    }

    private void startSave(UiRecipient origin, SaveWorkflow.SaveRequest unsubmitted, long originalNoticeRevision) {
        if (host.disposed()) { unsubmitted.session().document().io().stop(); return; }
        var subject = unsubmitted.session().document();
        var bound = subject.binding().resource();
        if (!unsubmitted.externalOverwrite() && !unsubmitted.inspecting() && host.externalNotice(subject.documentId())
            && bound != null && (unsubmitted.purpose() != SaveWorkflow.SavePurpose.SAVE_AS
                || bound.id().equals(unsubmitted.operation().resource().id()))) {
            subject.io().cancel(unsubmitted.operation());
            try { unsubmitted = unsubmitted.inspectExternalOverwrite(); }
            catch (IOException failure) { notice(origin).error(failure.getMessage()); return; }
        }
        boolean global = origin.flow() == UiRecipient.Flow.WINDOW || isGlobalSave(unsubmitted);
        UiRecipient recipient = !global && origin.scope() == UiRecipient.Scope.PRESENTATION
            && Objects.equals(origin.viewId(), unsubmitted.session().viewId()) ? origin
            : saveRecipient(unsubmitted.session().viewId(), global ? UiRecipient.Flow.WINDOW : UiRecipient.Flow.LOCAL);
        if (!current(recipient)) { unsubmitted.session().document().io().cancel(unsubmitted.operation()); return; }
        SaveWorkflow.SaveRequest request = unsubmitted.submission() == null
            ? unsubmitted.submitted(recipient.state().saveAsInput.text(), recipient.state().filenameRevision) : unsubmitted;
        if (documentIo.busy()) {
            request.session().document().io().cancel(request.operation());
            notice(recipient).info("A file operation is already in progress; retry saving after it finishes");
            setModal(recipient, request.origin()); return;
        }
        pendingSave = request;
        var notice = notice(recipient);
        String progress = SaveProgressPresentation.message(request.operation().progress(), saveEscapeAvailable(recipient));
        if (originalNoticeRevision < 0) notice.info(progress);
        else UiEffects.information(notice, progress, originalNoticeRevision);
        String metadataWarning = notesSave.warning(request.session().document().documentId());
        boolean metadataWarningShown = metadataWarning != null && (originalNoticeRevision < 0 || !UiEffects.preserveNotice(notice, originalNoticeRevision));
        if (metadataWarningShown)
            notice.warning(progress + UiSymbols.label(" · ") + metadataWarning);
        var autoStage = request.purpose() == SaveWorkflow.SavePurpose.CURRENT && !request.inspecting()
            && request.origin().saveContinuation() == SaveContinuation.NONE ? host.autoStage(subject) : null;
        SaveUiAttempt attempt = new SaveUiAttempt(request, recipient,
            originalNoticeRevision < 0 || metadataWarningShown ? notice.revision() : originalNoticeRevision, autoStage);
        pendingSaveUi = attempt;
        documentIo.submitSave(() -> GitAutoStage.perform(autoStage, request::perform), completion -> {
            boolean currentAttempt = pendingSave == request && pendingSaveUi == attempt;
            if (currentAttempt) { pendingSave = null; pendingSaveUi = null; }
            // Domain receipts are processed even when their UI address retired.
            var work = completion.value();
            var transition = request.accept(work == null ? null : work.completion(), completion.failure());
            if (transition instanceof DocumentIoCoordinator.Saved saved) {
                host.saved(saved);
                if (work.stage() instanceof dev.tuink.project.git.RepositoryStage.AutoStaged) host.autoStaged();
            }
            else {
                if (!(transition instanceof DocumentIoCoordinator.Approval)) host.saveStopped(request.session().document().documentId());
                if (transition instanceof DocumentIoCoordinator.Failed) host.saveFailed(request.session().document());
            }
            closeOperationCompleted(completion.operation(), transition instanceof DocumentIoCoordinator.Saved
                ? ApplicationCloseWorkflow.Outcome.SAVED : transition instanceof DocumentIoCoordinator.Ignored
                ? ApplicationCloseWorkflow.Outcome.CANCELLED : ApplicationCloseWorkflow.Outcome.FAILED);
            if (transition instanceof DocumentIoCoordinator.Ignored) {
                if (currentAttempt && !host.disposed() && current(recipient)
                    && work != null && work.completion().cancelled()) notice(recipient).info("Save cancelled");
                afterDocumentIo(); return;
            }
            if (host.disposed()) {
                if (current(recipient) && transition instanceof DocumentIoCoordinator.Failed failed)
                    notice(recipient).error(SaveTargetPolicy.saveErrorMessage(failed.failure()));
                return;
            }
            if (currentAttempt && current(recipient)) {
                boolean performed = completion.succeeded() && work.completion().succeeded();
                host.onOwner(() -> completeSaveOnOwner(attempt, transition, performed, work));
            } else {
                if (transition instanceof DocumentIoCoordinator.Approval approval) request.session().document().io().cancel(approval.confirmation());
                if (transition instanceof DocumentIoCoordinator.Saved) {
                    refreshLivePreviewBinding(request); host.refreshHighlighter(request.session().document().documentId());
                    if (currentAttempt && isGlobalSave(request) && closing.state().phase() == ApplicationCloseWorkflow.Phase.SAVING) {
                        UiRecipient window = UiRecipient.window(windowUi.globalUi, null);
                        host.onOwner(() -> applySaveResult(window, SaveWorkflow.quit(saveContext(window), ConfirmChoice.SAVE),
                            request.session().document().documentId()));
                    }
                } else if (currentAttempt && isGlobalSave(request) && transition instanceof DocumentIoCoordinator.Failed failed) {
                    UiRecipient window = UiRecipient.window(windowUi.globalUi, null);
                    applySaveResult(window, new SaveWorkflow.Result(true, UiModalState.quitConfirm(), -1, -1,
                        SaveFlowController.TextInputEffect.none(), SaveWorkflow.Notice.error(SaveTargetPolicy.saveErrorMessage(failed.failure())),
                        false, false), null);
                }
            }
            afterDocumentIo();
        });
    }

    private static boolean isGlobalSave(SaveWorkflow.SaveRequest request) {
        return request.purpose() == SaveWorkflow.SavePurpose.QUIT || request.origin().saveContinuation() == SaveContinuation.QUIT;
    }

    private void completeSaveOnOwner(SaveUiAttempt attempt, DocumentIoCoordinator.Transition transition, boolean performed,
                                     GitAutoStage.Save work) {
        if (!current(attempt.recipient())) return;
        SaveWorkflow.SaveRequest request = attempt.request();
        UiRecipient recipient = attempt.recipient();
        SaveWorkflow.Result result = SaveWorkflow.complete(saveContext(recipient), request, transition);
        boolean succeeded = performed && result.notice().kind() != SaveWorkflow.NoticeKind.ERROR;
        if (transition instanceof DocumentIoCoordinator.Saved saved) {
            PreviewTab previous = livePreviewOf(request.session().document().documentId());
            refreshLivePreviewBinding(request);
            if (previous != null && previous.presentationId().equals(recipient.presentationId()))
                recipient = recipient.afterAcceptedSaveRebind(livePreviewOf(request.session().document().documentId()), request.operation(), saved);
        }
        boolean standalone = request.purpose() == SaveWorkflow.SavePurpose.CURRENT
            || request.purpose() == SaveWorkflow.SavePurpose.SAVE_AS && request.origin().saveContinuation() == SaveContinuation.NONE;
        long filenameRevision = request.submission().filenameRevision();
        boolean sameFilename = recipient.state() == attempt.recipient().state()
            && recipient.state().filenameRevision == filenameRevision
            && recipient.state().saveAsInput.text().equals(request.submission().filename());
        if (request.inspecting() && succeeded && result.pendingSave() != null && standalone) {
            startSave(recipient, result.pendingSave(), attempt.noticeRevision());
        } else if (!request.inspecting() && succeeded && standalone) {
            if (result.refreshSavedHighlighter()) host.refreshHighlighter(request.session().document().documentId());
            if (sameFilename) applyFilenameEffect(recipient, result.filename());
            applySaveNotice(recipient, work.notice(result.notice()), attempt.noticeRevision());
        } else {
            // Continuations may address another document. Resolve that stable
            // target explicitly; the completed owner's edited fields remain its own.
            ViewId nextView = result.modalState().targetViewId();
            if (nextView == null && result.pendingSave() != null) nextView = result.pendingSave().session().viewId();
            if (nextView == null && result.activateTabIndex() >= 0 && result.activateTabIndex() < tabs.size())
                nextView = tabs.get(result.activateTabIndex()).documentSession().viewId();
            UiRecipient next = nextView == null || Objects.equals(nextView, recipient.viewId()) ? recipient
                : saveRecipient(nextView, recipient.flow());
            if (!current(next)) {
                if (result.pendingSave() != null) result.pendingSave().session().document().io().cancel(result.pendingSave().operation());
                return;
            }
            boolean sameOwner = next.state() == recipient.state();
            applySaveResultOnOwner(next, result, request.session().document().documentId(), sameOwner ? attempt.noticeRevision() : -1,
                sameOwner && !sameFilename);
        }
        String metadataWarning = notesSave.warning(request.session().document().documentId());
        if (transition instanceof DocumentIoCoordinator.Saved && metadataWarning != null && current(recipient)
            && !notice(recipient).isError() && !UiEffects.preserveNotice(notice(recipient), attempt.noticeRevision()))
            notice(recipient).warning(work.notice(SaveWorkflow.Notice.success("Saved")).message() + UiSymbols.label(" · ") + metadataWarning);
    }

    private void applySaveNotice(UiRecipient recipient, SaveWorkflow.Notice effect, long submittedRevision) {
        if (current(recipient)) UiEffects.notice(notice(recipient), effect, submittedRevision);
    }

    /** Revoke publication rights before dropping a preparation worker's late reply. */
    DocumentIoCoordinator.CancelResult cancelPendingSave(ViewId owner) {
        host.cancelGitSave(owner);
        SaveWorkflow.SaveRequest request = pendingSave;
        if (request == null || owner != null && !owner.equals(request.session().viewId())) {
            return DocumentIoCoordinator.CancelResult.IDLE;
        }
        SaveUiAttempt attempt = pendingSaveUi;
        DocumentIoCoordinator.CancelResult result = request.session().document().io().cancel(request.operation());
        if (result == DocumentIoCoordinator.CancelResult.CANCELLED) {
            documentIo.cancelSave();
            pendingSave = null;
            if (pendingSaveUi == attempt) pendingSaveUi = null;
            if (closing.state().phase() != ApplicationCloseWorkflow.Phase.CANCELLING)
                closing.cancel();
            reportSaveStatus(attempt, () -> "Save cancelled", false);
        } else if (result == DocumentIoCoordinator.CancelResult.DRAINING_WRITE) {
            reportSaveStatus(attempt, () -> UiSymbols.label("Finishing save…"), false);
        }
        return result;
    }

    void updateSaveProgress() {
        SaveUiAttempt attempt = pendingSaveUi;
        if (attempt == null || pendingSave != attempt.request() || host.disposed()) return;
        SaveWorkflow.SaveRequest request = attempt.request();
        if (isGlobalSave(request) && request.operation().publishing())
            applyCloseDecision(closing.publishing(documentIo.pendingOperation(), System.nanoTime()));
        reportSaveStatus(attempt,
            () -> SaveProgressPresentation.message(request.operation().progress(), saveEscapeAvailable(attempt.recipient())), true);
    }

    private boolean saveEscapeAvailable(UiRecipient recipient) {
        return !recipient.state().searchMode && !recipient.state().openFileMode && modalState(recipient).isNone()
            && (background(recipient) || !host.menuOpen());
    }

    private void reportSaveStatus(SaveUiAttempt attempt, Supplier<String> text, boolean preserveAlerts) {
        if (attempt == null || !current(attempt.recipient())) return;
        var notice = notice(attempt.recipient());
        if (preserveAlerts && notice.requiresAttention() || UiEffects.preserveNotice(notice, attempt.noticeRevision())) return;
        String message = text.get();
        boolean changed = !message.equals(notice.message);
        if (changed) { notice.info(message); host.invalidate(); }
    }

    void requestWindowClose(UiRecipient recipient) {
        if (host.disposed()) return;
        if (host.gitBusy()) {
            pendingGitQuit = recipient;
            host.stopGit();
            notice().persistentInfo(UiSymbols.label("Finishing Git operation before quitting…")); host.invalidate(); return;
        }
        for (var request : List.copyOf(snapshotCloses.values()))
            if (request.quit()) cancelSnapshotClose(request.presentation());
        applyCloseDecision(closing.request(recipient, documentIo.pendingOperation()));
    }

    private boolean confirmDirtyDocuments() {
        return host.confirmOnClose() && (host.dirtySources()
            || sessionContext.presentations().stream().anyMatch(this::unsavedSnapshot));
    }

    private boolean unsavedSnapshot(WindowTab tab) {
        return tab instanceof PreviewTab preview && preview.source() instanceof DocumentPreview.ClosedSnapshot frozen
            && (host.unsavedRemoval(frozen.subject().documentId()) || frozen.subject().unsavedExternalChanges());
    }

    private void cancelSnapshotClose(PresentationId presentation) {
        var request = snapshotCloses.remove(presentation);
        if (request != null && request.quit()) closing.cancel();
    }

    void chooseSnapshotClose(ConfirmChoice choice) {
        var request = snapshotCloses.get(sessionContext.activePresentation().presentationId());
        WindowTab current = sessionContext.presentation(request.presentation());
        if (!(current instanceof PreviewTab preview) || !(preview.source() instanceof DocumentPreview.ClosedSnapshot frozen)
            || frozen.subject() != request.subject()) { cancelSnapshotClose(request.presentation()); setModal(UiModalState.none()); return; }
        setModal(UiModalState.none());
        switch (choice) {
            case CANCEL -> cancelSnapshotClose(request.presentation());
            case DISCARD -> {
                snapshotCloses.remove(request.presentation());
                host.closePreview(preview.presentationId());
            }
            case SAVE -> saveSnapshotForClose(preview);
        }
        host.invalidate();
    }

    private void saveAllForWindow() {
        host.onOwner(this::saveAllForWindowOnOwner);
    }

    private void saveAllForWindowOnOwner() {
        var candidates = sessionContext.presentations().stream()
            .filter(tab -> tab instanceof PreviewTab preview && preview.source() instanceof DocumentPreview.ClosedSnapshot)
            .map(tab -> new DocumentSaveWorkflow.Document(new DocumentSaveWorkflow.Presentation(tab.presentationId()),
                ((DocumentPreview.ClosedSnapshot) ((PreviewTab) tab).source()).subject())).toList();
        var detached = DocumentSaveWorkflow.nextDetached(candidates);
        if (detached != null) {
            var id = ((DocumentSaveWorkflow.Presentation) detached.id()).id();
            var preview = (PreviewTab) sessionContext.presentation(id);
            snapshotCloses.put(id, new SnapshotClose(id, ((DocumentPreview.ClosedSnapshot) preview.source()).subject(), true));
            windowUi.clearWindowModal();
            host.activatePresentation(sessionContext.presentations().indexOf(preview));
            saveSnapshotForClose(preview);
            host.invalidate();
            return;
        }
        UiRecipient window = UiRecipient.window(windowUi.globalUi, null);
        applySaveResult(window, SaveWorkflow.quit(saveContext(window), ConfirmChoice.SAVE), null);
    }

    private void saveSnapshotForClose(PreviewTab preview) {
        var subject = ((DocumentPreview.ClosedSnapshot) preview.source()).subject();
        if (subject.binding().resource() == null) snapshotSaves.openSaveAs(preview);
        else snapshotSaves.saveCurrent(preview);
    }

    /** Ordered cancellation precedes any dirty decision or publication wait. */
    private void prepareWindowClose() {
        host.cancelPreparations();
        documentIo.cancelRead();
        snapshotSaves.cancelPendingForClose();
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab instanceof PreviewTab preview && preview.source() instanceof DocumentPreview.ClosedSnapshot)
                snapshotSaves.cancel(preview);
        }
        cancelPendingSave(null);
        var operation = documentIo.pendingOperation();
        var policy = operation != null && operation == snapshotSaves.pendingOperation()
            ? ApplicationCloseWorkflow.Policy.SNAPSHOT_RETAIN : ApplicationCloseWorkflow.Policy.LIVE_RECOVERY;
        var continuation = pendingSave != null && isGlobalSave(pendingSave)
            ? ApplicationCloseWorkflow.Continuation.SAVE_ALL : ApplicationCloseWorkflow.Continuation.RECHECK_DOCUMENTS;
        applyCloseDecision(closing.prepared(operation, policy, continuation,
            System.nanoTime(), confirmDirtyDocuments()));
    }

    private void applyCloseDecision(ApplicationCloseWorkflow.Decision<UiRecipient, DocumentIoController.Operation> decision) {
        if (host.disposed() || decision.effect() == ApplicationCloseWorkflow.Effect.NONE && decision.state() == closing.state()) return;
        if (decision.effect() == ApplicationCloseWorkflow.Effect.EXPIRE_LIVE_SAVE) {
            // expireSave may collect a just-ready receipt and run a replacement
            // operation. Keep the old WAITING state until that check resolves.
            try { documentIo.expireSave(decision.state().waiting().operation()); }
            catch (IllegalStateException unknown) { closing.apply(decision); throw unknown; }
            return;
        }
        closing.apply(decision);
        switch (decision.effect()) {
            case NONE, EXIT -> { }
            case CANCEL_PREPARATION -> prepareWindowClose();
            case CONFIRM -> setModal(UiRecipient.window(windowUi.globalUi, null), UiModalState.quitConfirm());
            case SAVE_ALL -> saveAllForWindow();
            case WAIT -> {
                if (current(closing.state().recipient())) notice(closing.state().recipient()).info(
                    closing.state().waiting().policy() == ApplicationCloseWorkflow.Policy.SNAPSHOT_RETAIN
                        ? UiSymbols.label("Finishing snapshot save before quitting…") : UiSymbols.label("Finishing save…"));
            }
            case RETAIN_SNAPSHOT -> {
                if (current(closing.state().recipient())) notice(closing.state().recipient()).warning(
                    "Snapshot save outcome is still pending; the preview stays open. Verify the file before retrying quit.");
            }
            case EXPIRE_LIVE_SAVE -> throw new IllegalStateException("Live expiry must check its exact worker first");
        }
        host.invalidate();
    }

    long nanosUntilCloseDeadline(long now) {
        return closing.state().nanosUntilWakeup(documentIo.pendingOperation(), now);
    }

    void checkWindowCloseDeadline(long now) {
        var decision = closing.tick(documentIo.pendingOperation(), now);
        if ((decision.effect() == ApplicationCloseWorkflow.Effect.RETAIN_SNAPSHOT
            || decision.effect() == ApplicationCloseWorkflow.Effect.EXPIRE_LIVE_SAVE)
            && documentIo.collect(decision.state().waiting().operation())) return;
        applyCloseDecision(decision);
    }

    private void closeOperationCompleted(DocumentIoController.Operation operation, ApplicationCloseWorkflow.Outcome outcome) {
        if (!host.disposed()) applyCloseDecision(closing.completed(operation, outcome, confirmDirtyDocuments()));
    }

    void snapshotSaveCompleted(SnapshotSaveController.Completion completion) {
        if (completion.transition() instanceof DocumentIoCoordinator.Saved saved) host.saved(saved);
        else if (completion.transition() instanceof DocumentIoCoordinator.Failed) host.snapshotFailed();
        DocumentId completed = switch (completion.transition()) {
            case DocumentIoCoordinator.Saved saved -> saved.documentId();
            case DocumentIoCoordinator.Failed failed -> failed.documentId();
            case DocumentIoCoordinator.Ignored ignored -> ignored.documentId();
            case null, default -> null;
        };
        for (var request : List.copyOf(snapshotCloses.values())) {
            if (!request.subject().documentId().equals(completed)
                || !(sessionContext.presentation(request.presentation()) instanceof PreviewTab preview)
                || !(preview.source() instanceof DocumentPreview.ClosedSnapshot frozen) || frozen.subject() != request.subject()) continue;
            if (completion.transition() instanceof DocumentIoCoordinator.Saved) {
                snapshotCloses.remove(request.presentation());
                if (request.quit()) saveAllForWindow();
                else host.closePreview(preview.presentationId());
                host.invalidate();
                return;
            }
            if (completion.transition() instanceof DocumentIoCoordinator.Failed
                || completion.transition() instanceof DocumentIoCoordinator.Ignored) cancelSnapshotClose(request.presentation());
        }
        closeOperationCompleted(completion.operation(), completion.transition() instanceof DocumentIoCoordinator.Saved
            ? ApplicationCloseWorkflow.Outcome.SAVED : ApplicationCloseWorkflow.Outcome.FAILED);
        host.invalidate();
    }
}
