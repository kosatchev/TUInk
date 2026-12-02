package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.tui.flow.SaveContinuation;
import dev.tuink.tui.flow.UiModalState;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Owns window modal state and routes outcomes to captured presentation lifetimes. */
final class WindowUiController {
    final TabUiState globalUi = new TabUiState();
    private UiModalState windowModal = UiModalState.none();
    private final Map<ViewId, PresentationId> savePresentationOwners = new HashMap<>();
    private final TerminalEditorApp host;
    private final TerminalEditorApp.SessionContext workspace;
    private final WindowPointerCapture pointerCapture;
    private final Runnable surfaceChanged;
    private final Supplier<ViewId> activeView;

    WindowUiController(TerminalEditorApp host, TerminalEditorApp.SessionContext workspace,
        WindowPointerCapture pointerCapture, Runnable surfaceChanged, Supplier<ViewId> activeView) {
        this.host = host; this.workspace = workspace; this.pointerCapture = pointerCapture;
        this.surfaceChanged = surfaceChanged; this.activeView = activeView;
    }

    UiModalState windowModal() { return windowModal; }

    void saveOwner(ViewId view, PresentationId presentation) { savePresentationOwners.put(view, presentation); }
    void forgetSaveOwner(ViewId view) { savePresentationOwners.remove(view); }
    void pruneSaveOwners() {
        savePresentationOwners.entrySet().removeIf(entry -> !(workspace.presentation(entry.getValue()) instanceof PreviewTab preview)
            || !(preview.source() instanceof DocumentPreview.LiveSource source) || !source.viewId().equals(entry.getKey()));
    }

    WindowTab presentation() { return workspace.activePresentation(); }

    TabUiState ui() { return workspace.activePresentation().uiState(); }

    TabUiState focusUi() {
        return !windowModal.isNone() ? globalUi : ui();
    }

    UiModalState modalState() {
        return !windowModal.isNone() ? windowModal : ui().modalState;
    }

    static boolean globalModal(UiModalState modal) {
        return modal.isQuitConfirm() || modal.isRecoveryConfirm() || modal.isSettingsConfirm() || modal.isExplorerFiles()
            || modal.isProjectSearchSettings() || modal.isNotesDialog() || modal.isGitDialog();
    }

    void setModal(UiModalState modal) {
        Objects.requireNonNull(modal, "modal");
        if (!modal.isNone()) ui().searchModes.dismissPopup();
        if (!modalState().equals(modal) && pointerCapture.active())
            surfaceChanged.run();
        if (modal.isNone() && !windowModal.isNone()) {
            var message = globalUi.notification;
            if (message != null && message.message != null) {
                var replacement = host.new NotificationState();
                workspace.activePresentation().uiState().notification = message;
                globalUi.notification = replacement;
            }
            clearWindowModal();
            return;
        }
        if (globalModal(modal)) {
            windowModal = modal;
        } else {
            clearWindowModal();
            ui().modalState = modal;
        }
    }

    void clearWindowModal() {
        if (windowModal.isNone()) return;
        globalUi.confirmFocusManager.activeScopeId().ifPresent(globalUi.confirmFocusManager::deactivate);
        globalUi.confirmPromptState = null;
        globalUi.confirmScopeId = null;
        globalUi.blockingFocusOwner = null;
        globalUi.blockingContentFocused = false;
        windowModal = UiModalState.none();
    }

    TerminalEditorApp.NotificationState notice() {
        TabUiState owner = focusUi();
        if (owner.notification == null) owner.notification = host.new NotificationState();
        return owner.notification;
    }

    UiRecipient currentRecipient() {
        return windowModal.isNone() ? UiRecipient.presentation(workspace.activePresentation(),
            ui().modalState.saveContinuation() == SaveContinuation.QUIT ? UiRecipient.Flow.WINDOW : UiRecipient.Flow.LOCAL)
            : UiRecipient.window(globalUi, windowModal.targetViewId() == null ? activeView.get() : windowModal.targetViewId());
    }

    UiRecipient saveRecipient(ViewId view, UiRecipient.Flow flow) {
        if (view == null) return null;
        if (flow == UiRecipient.Flow.LOCAL) {
            PresentationId id = savePresentationOwners.get(view);
            if (id != null && workspace.presentation(id) instanceof PreviewTab preview
                && preview.source() instanceof DocumentPreview.LiveSource live && live.viewId().equals(view))
                return UiRecipient.presentation(preview, flow);
        }
        var source = workspace.source(view);
        return source == null ? null : UiRecipient.presentation(source, flow);
    }

    boolean current(UiRecipient recipient) {
        return recipient != null && recipient.current(workspace, globalUi);
    }

    boolean background(UiRecipient recipient) {
        return recipient.flow() == UiRecipient.Flow.LOCAL && recipient.scope() == UiRecipient.Scope.PRESENTATION
            && !recipient.presentationId().equals(workspace.activePresentation().presentationId());
    }

    UiModalState modalState(UiRecipient recipient) {
        return recipient.scope() == UiRecipient.Scope.WINDOW ? windowModal : recipient.state().modalState;
    }

    TerminalEditorApp.NotificationState notice(UiRecipient recipient) {
        if (recipient.state().notification == null) recipient.state().notification = host.new NotificationState();
        return recipient.state().notification;
    }

    void setModal(UiRecipient recipient, UiModalState modal) {
        if (!current(recipient)) return;
        if ((recipient.flow() == UiRecipient.Flow.WINDOW || !background(recipient))
            && !modalState().equals(modal) && pointerCapture.active())
            surfaceChanged.run();
        if (globalModal(modal)) {
            if (recipient.flow() == UiRecipient.Flow.WINDOW || !background(recipient)) windowModal = modal;
        } else {
            if (recipient.flow() == UiRecipient.Flow.WINDOW) {
                if (modal.isNone() && !windowModal.isNone()) handOffWindowNotice(recipient);
                clearWindowModal();
            }
            recipient.state().modalState = modal;
        }
    }

    void handOffWindowNotice(UiRecipient recipient) {
        UiRecipient destination = recipient.scope() == UiRecipient.Scope.PRESENTATION ? recipient
            : saveRecipient(recipient.viewId(), UiRecipient.Flow.WINDOW);
        if (!current(destination) || globalUi.notification == null || globalUi.notification.message == null) return;
        destination.state().notification = globalUi.notification;
        globalUi.notification = host.new NotificationState();
    }
}
