package dev.tuink.tui;

import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.UiModalState;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.FrozenDocumentSource;

/** Complete UI lifecycle of a format/reopen draft; file work belongs to DocumentFormatWorkflow. */
final class DocumentFormatController {
    interface Host {
        boolean ioBusy();
        boolean live();
        ActiveSurface surface();
        TuiDocumentSession document();
        FrozenDocumentSource previewSource(PreviewTab preview);
        void prepareDialog();
        void presentDialog();
        void closedDialog();
        void openPicker(DocumentOpenMode mode);
        boolean reopenAllowed(TuiDocumentSession document, DocumentLoad loaded);
        void reopened(TuiDocumentSession document);
        void invalidate();
    }
    private final DocumentFormatWorkflow workflow;
    private final WindowUiController ui;
    private final UiSessionState settings;
    private final Host host;

    DocumentFormatController(DocumentFormatWorkflow workflow, WindowUiController ui, UiSessionState settings, Host host) {
        this.workflow = workflow; this.ui = ui; this.settings = settings; this.host = host;
    }

    boolean handle(TuinkCommand command) {
        DocumentFormatDialogView.Purpose purpose = switch (command) {
            case DOCUMENT_FORMAT -> DocumentFormatDialogView.Purpose.FORMAT;
            case DOCUMENT_OPEN_ENCODING -> DocumentFormatDialogView.Purpose.OPEN;
            case DOCUMENT_REOPEN_ENCODING -> DocumentFormatDialogView.Purpose.REOPEN;
            default -> null;
        };
        if (purpose != null) {
            var presentation = ui.presentation();
            var source = presentation instanceof TerminalEditorApp.EditorTab editor ? editor : null;
            if (source == null && purpose != DocumentFormatDialogView.Purpose.OPEN) {
                ui.notice().info("Use the source tab to change or reopen its format"); return true;
            }
            if (host.ioBusy() || source != null && source.documentSession().document().io().busy()) {
                ui.notice().info("A file operation is already in progress");
                return true;
            }
            if (purpose == DocumentFormatDialogView.Purpose.REOPEN && source.state().getCurrentResource() == null) {
                ui.notice().info("Save this document before reopening it with an encoding");
                return true;
            }
            host.prepareDialog();
            dev.tuink.editor.format.DocumentFormatSummary summary;
            if (presentation instanceof PreviewTab preview) {
                FrozenDocumentSource captured = host.previewSource(preview);
                boolean finalNewline = captured.text().lineCount() > 1
                    && captured.text().lineText(captured.text().lineCount() - 1).isEmpty();
                summary = dev.tuink.editor.format.DocumentFormatSummary.from(captured.metadata(), finalNewline);
            } else if (source != null) summary = source.documentSession().document().formatSummary();
            else summary = dev.tuink.editor.format.DocumentFormatSummary.from(
                dev.tuink.editor.storage.DocumentFileMetadata.newDocument(1), false);
            String indentation = purpose == DocumentFormatDialogView.Purpose.FORMAT
                ? source.tabSession().model().indentationStyle().label() : "";
            ui.ui().formatDialog = new DocumentFormatDialogView.State(purpose, summary, DocumentFormatDialogView.Target.ENCODING,
                indentation, settings.tabWidthSetting,
                purpose == DocumentFormatDialogView.Purpose.FORMAT ? source.tabSession().model().spaceIndentStep() : 0,
                dev.tuink.language.LanguageModules.detect(
                    source == null || source.state().getCurrentResource() == null ? null : source.state().getCurrentResource().nameHint(),
                    source == null ? "" : source.tabSession().model().lineText(0)));
            if (purpose == DocumentFormatDialogView.Purpose.FORMAT) ui.ui().formatDialog.analysis(source.tabSession().model().indentationSummary());
            host.presentDialog();
            host.invalidate();
            return true;
        }
        if (command != TuinkCommand.DOCUMENT_FORMAT_APPLY && command != TuinkCommand.DOCUMENT_FORMAT_CANCEL) return false;
        if (!ui.modalState().isDocumentFormat() || ui.ui().formatDialog == null) return true;
        if (command == TuinkCommand.DOCUMENT_FORMAT_CANCEL) {
            close();
            return true;
        }
        var draft = ui.ui().formatDialog;
        if (draft.busy) return true;
        String validation = draft.validationError();
        if (validation != null) {
            draft.error = validation;
            host.invalidate(); return true;
        }
        var access = DocumentFormatPolicy.apply(draft.purpose, host.surface());
        if (!access.allowed()) {
            draft.error = access.refusal();
            ui.notice().warning(access.refusal());
            host.invalidate();
            return true;
        }
        if (draft.purpose == DocumentFormatDialogView.Purpose.OPEN) {
            var mode = draft.openMode();
            close();
            host.openPicker(mode);
            host.invalidate();
            return true;
        }
        if (draft.purpose == DocumentFormatDialogView.Purpose.REOPEN && host.document().view().state().isDirty() && !draft.confirmDiscard) {
            draft.confirmDiscard = true;
            draft.requestedFocus = DocumentFormatDialogView.Target.CANCEL;
            host.invalidate();
            return true;
        }
        UiRecipient recipient = ui.currentRecipient();
        TabUiState owner = recipient.state();
        TuiDocumentSession document = host.document();
        long submittedNoticeRevision = ui.notice(recipient).revision();
        workflow.apply(document, draft, settings.resourceModeSetting,
            () -> host.live() && ui.current(recipient) && owner.formatDialog == draft,
            loaded -> host.reopenAllowed(document, loaded),
            outcome -> {
                if (!ui.current(recipient) || owner.formatDialog != draft) return;
                if (outcome.succeeded()) {
                    if (draft.purpose == DocumentFormatDialogView.Purpose.REOPEN)
                        host.reopened(document);
                    owner.formatDialog = null;
                    ui.setModal(recipient, UiModalState.none());
                    UiEffects.notice(ui.notice(recipient), SaveWorkflow.Notice.success(outcome.message()), submittedNoticeRevision);
                } else {
                    MessageRouting.deliver(outcome.message(), !ui.background(recipient) && ui.modalState().isDocumentFormat(),
                        message -> draft.error = message,
                        message -> {
                            var path = dev.tuink.storage.jvm.JvmDocumentStorage.pathOf(document.view().state().getCurrentResource());
                            ui.notice().error("Document format" + (path == null ? "" : " (" + path + ")") + ": " + message);
                        });
                }
                host.invalidate();
            });
        host.invalidate();
        return true;
    }

    void close() {
        var document = host.document();
        if (document != null && workflow.affects(document)) workflow.cancel();
        host.closedDialog();
        host.invalidate();
    }
}
