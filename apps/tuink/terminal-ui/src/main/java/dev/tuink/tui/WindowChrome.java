package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.widget.DialogFocusTraversal;
import dev.tuiframe.widget.SplitPane;
import dev.tuiframe.widget.TabBar;
import dev.tuiframe.widget.TabBarDrag;
import dev.tuiframe.widget.SurfaceContext;
import dev.tuiframe.widget.NoticeBanner;
import dev.tuiframe.widget.PathBar;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.tui.flow.DocumentSaveFormat;
import dev.tuink.tui.flow.UiModalState;
import dev.tuink.tui.render.EditorStyleAdapter;
import dev.tuink.tui.render.WindowTextPainter;
import dev.tuink.tui.ui.ConfirmBarView;
import dev.tuink.tui.ui.ConfirmPromptText;
import dev.tuink.tui.ui.InlinePromptBar;
import dev.tuink.tui.ui.NotificationBar;
import dev.tuink.tui.ui.OpenFileDialogController;
import dev.tuiframe.explorer.ui.PathPresentation;
import dev.tuink.tui.ui.SaveAsBarView;
import dev.tuink.tui.ui.SearchBarView;
import dev.tuink.tui.ui.TabBarView;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** Owner-thread preparation of the window around either content surface. Paint receives only its result. */
final class WindowChrome {
    /** Notification actions belong to the painted request, even before a preview exists. */
    record NoticePlacement(TerminalEditorApp.NotificationState owner, String text, Rect bounds) {
        Rect button(String label) {
            int start = text == null ? -1 : text.lastIndexOf(label);
            if (start < 0) return new Rect(0, 0, 0, 0);
            int offset = CellText.width(text.substring(0, start));
            int width = CellText.width(label);
            return offset + width <= bounds.width()
                ? new Rect(bounds.x() + offset, bounds.y(), width, bounds.height())
                : new Rect(0, 0, 0, 0);
        }

        boolean pressed(TerminalEditorApp.NotificationState expected, String label, PointerEvent event) {
            return owner == expected && event.kind() == PointerEvent.Kind.PRESS
                && event.button() == PointerEvent.Button.LEFT && button(label).contains(event.column(), event.row());
        }
    }

    record Input(TerminalEditorApp host, TerminalEditorApp.SessionContext context,
        UiSessionState preferences, Supplier<ActiveSurface> surfaceSource, TabUiState tab, TabUiState focus, UiModalState modal,
        TerminalEditorApp.NotificationState notice, int recoveryEntryCount, int rows, int cols,
        TopMenuController menu, CommandRouter commands, TabStrip tabs) {
        Input {
            Objects.requireNonNull(host); Objects.requireNonNull(context); Objects.requireNonNull(preferences);
            Objects.requireNonNull(surfaceSource); Objects.requireNonNull(tab); Objects.requireNonNull(focus); Objects.requireNonNull(modal);
            Objects.requireNonNull(notice); Objects.requireNonNull(menu); Objects.requireNonNull(commands);
            Objects.requireNonNull(tabs);
            if (rows < 2 || cols < 1 || recoveryEntryCount < 0) throw new IllegalArgumentException("Invalid window viewport");
        }

        Input(TerminalEditorApp host, TerminalEditorApp.SessionContext context,
            UiSessionState preferences, ActiveSurface surface, TabUiState tab, TabUiState focus, UiModalState modal,
            TerminalEditorApp.NotificationState notice, int recoveryEntryCount, int rows, int cols,
            TopMenuController menu, CommandRouter commands, TabStrip tabs) {
            this(host, context, preferences, () -> surface, tab, focus, modal, notice, recoveryEntryCount,
                rows, cols, menu, commands, tabs);
            Objects.requireNonNull(surface);
        }

        ActiveSurface surface() { return Objects.requireNonNull(surfaceSource.get()); }
    }

    /** Source/Preview supply only content decisions, never an editor backend to the shared preparation. */
    record Content(ActiveSurface surface, Rect bounds, String status, boolean[] tabMatchFlags) {
        Content { Objects.requireNonNull(surface); Objects.requireNonNull(bounds); Objects.requireNonNull(status); }
    }

    record Result(FrameComposition.Surface surface, FrameComposition.Layers layers,
        SearchBarView.Placement search) {}

    record Prepared(Input input, boolean showTabs, int contentTopRow, Rect dialogViewport,
        SplitPane explorerSplit, Rect documentPane,
        InlinePromptBar prompt, NotificationBar notification, SaveAsBarView.Placement saveAs,
        ConfirmBarView.Placement confirm, SearchBarView.Placement search, WindowTextPainter.Layout textLayout,
        NoticeBanner.Placement deletedNotice, NoticeBanner.Placement externalNotice, PathBar.Placement pathBar,GitMergeView.Placement merge) {
        Rect contentBounds(boolean reserveNotification) {
            return new Rect(documentPane.x(), contentTopRow, documentPane.width(), Math.max(0,
                input.rows() - 1 - contentTopRow - prompt.height() - (reserveNotification ? notification.height() : 0)
                    - (deletedNotice == null ? 0 : deletedNotice.bounds().height())
                    - (externalNotice == null ? 0 : externalNotice.bounds().height())));
        }
        Result finish(Content content) { return complete(this, content); }
    }

    /** Shared strip lifetime uses presentation identity, never a retained editing state. */
    static final class TabStrip {
        final TabBarDrag<PresentationId> drag = new TabBarDrag<>();
        private TabBar.State state;
        private PresentationId active;
        private int activeIndex = -1;
        private Rect placedBounds;
        private TabBarView.Placement previous;

        TabStrip() { this(TabBar.State.initial()); }
        TabStrip(TabBar.State state) { this.state = Objects.requireNonNull(state); }
        void adopt(TabBar.State next) { state = Objects.requireNonNull(next); }
        void invalidateLayout() { placedBounds = null; }

        boolean tick(TabBarView.Placement placement, long now) {
            if (placement == null) return false;
            var update = drag.tick(placement.widgetPlacement(), now);
            if (update.changed()) state = update.state();
            return update.changed();
        }

        private TabBarView.Placement place(Input input, List<TabBarView.TabItem> items, boolean show, Rect pane) {
            if (!show) { drag.cancel(); previous = null; active = null; return null; }
            int nextIndex = input.context().activePresentationIndex();
            PresentationId nextActive = input.context().activePresentation().presentationId();
            var view = TabBarView.build(items, nextIndex, state);
            Rect bounds = new Rect(pane.x(), 1, pane.width(), 1), clip = new Rect(0, 0, input.cols(), input.rows());
            var placement = !Objects.equals(active, nextActive) || activeIndex != nextIndex || !bounds.equals(placedBounds)
                ? view.placeRevealingActive(bounds, clip) : view.placeKeepingActiveVisible(bounds, clip, previous);
            drag.synchronize(placement.enabled() ? placement.widgetPlacement() : null,
                input.context().presentations().stream().map(WindowTab::presentationId).toList());
            active = nextActive; activeIndex = nextIndex; placedBounds = bounds;
            state = placement.state(); previous = placement;
            return placement.withInsertionMarker(drag.insertionIndex(placement.widgetPlacement()));
        }
    }

    private WindowChrome() {}

    /** The document container width is independent of its local footer height. */
    static Rect documentPane(Input input) {
        Rect workspace = new Rect(0, 1, input.cols(), Math.max(0, input.rows() - 1));
        if (!input.preferences().sidebar.visible) return workspace;
        return SplitPane.sideBySide(workspace, input.preferences().sidebar.preferredWidth, 16, 24).secondBounds();
    }

    static Prepared prepare(Input input, SearchBarView searchBar) {
        var host = input.host(); var tab = input.tab(); var focus = input.focus(); var modal = input.modal();
        boolean showTabs = input.preferences().showTabBarSetting && input.context().presentations().size() > 1;
        int top = showTabs ? 2 : 1;
        int availableRows = Math.max(1, input.rows() - top - 1);
        boolean windowPrompt = modal.isQuitConfirm() || modal.isRecoveryConfirm() || modal.isSettingsConfirm();
        int promptWidth = windowPrompt ? input.cols() : documentPane(input).width();
        NotificationBar notification = NotificationBar.of(input.notice().message, EditorStyleAdapter.toEditor(input.notice().style()));
        var prompt = InlinePromptBar.hidden();
        SaveAsBarView saveAs = null;
        ConfirmBarView confirm = null;
        SearchBarView activeSearch = TerminalEditorApp.searchOwnsInteractiveRow(modal) && !tab.openFileMode ? searchBar : null;
        if (modal.isSaveAs()) {
            saveAs = SaveAsBarView.build(modal.saveFormat() == DocumentSaveFormat.UTF8
                ? "Save UTF-8: " : SaveAsBarView.DEFAULT_LABEL, tab.saveAsInput, promptWidth);
            prompt = InlinePromptBar.of(saveAs.row(), EditorStyleAdapter.toEditor(host.styles.windows().promptAlert()), 1);
        } else {
            confirm = confirmation(input, availableRows, promptWidth);
            if (confirm != null) prompt = InlinePromptBar.of(confirm.row(), EditorStyleAdapter.toEditor(host.styles.windows().promptAlert()), 1);
            else if (activeSearch != null) prompt = InlinePromptBar.of(activeSearch.text(), EditorStyleAdapter.toEditor(host.styles.windows().searchBar()), 1);
        }
        var window = SurfaceContext.root(new Rect(0, 0, input.cols(), input.rows()), host.explorerWidgetTheme(true));
        var workspace = window.child(new Rect(0, 1, input.cols(), Math.max(0, input.rows() - 1)));
        Rect body = new Rect(0, 1, input.cols(), Math.max(0, input.rows() - (windowPrompt ? 2 : 1)
            - (windowPrompt ? prompt.height() + notification.height() : 0)));
        var explorerSplit = input.preferences().sidebar.prepareLayout(body);
        Rect allocated = explorerSplit == null ? body : explorerSplit.secondBounds();
        Rect documentPane = new Rect(allocated.x(), 1, allocated.width(), Math.max(0, input.rows() - 1));
        PathBar.Placement pathBar = null;
        var pathDocument = TerminalEditorApp.documentId(input.context().activePresentation());
        var pathDeleted = input.surface().logMode() ? null : host.deletedNotices.banner(pathDocument);
        var pathExternal = input.surface().logMode() ? null : host.externalNoticeBanner(pathDocument);
        int pathNoticeRows = windowPrompt ? 0
            : (pathDeleted == null ? 0 : pathDeleted.preferredHeight(documentPane.width()))
                + (pathExternal == null ? 0 : pathExternal.preferredHeight(documentPane.width()));
        if (pathDocument != null && input.preferences().showDocumentPathSetting && documentPane.width() > 0
            && input.rows() - 1 - top - prompt.height() - notification.height() - pathNoticeRows >= 2) {
            pathBar = host.documentPaths.component(host, input.context(), input.preferences().project.root())
                .layout(new Rect(documentPane.x(), top, documentPane.width(), 1));
            top++;
        }
        GitMergeView.Placement merge=null;
        if(tab.merge!=null&&input.context().activePresentation() instanceof TerminalEditorApp.EditorTab){
            merge=tab.merge.place(new Rect(documentPane.x(),top,documentPane.width(),Math.max(0,input.rows()-1-top-prompt.height()-notification.height()-pathNoticeRows)));
            if(merge!=null)top+=merge.bounds().height();
        }
        var document = workspace.child(new Rect(documentPane.x(), top - 1, documentPane.width(), Math.max(0, input.rows() - top)));
        var footerParent = windowPrompt
            ? window.child(new Rect(0, top, input.cols(), Math.max(0, input.rows() - top))) : document;
        Rect clip = footerParent.clip();
        int promptTop = input.rows() - 1 - prompt.height();
        var promptSurface = footerParent.child(new Rect(0, promptTop - footerParent.bounds().y(),
            footerParent.bounds().width(), prompt.height()));
        dev.tuiframe.widget.Theme controls = saveAs != null ? host::resolveSaveAsWidgetStyle
            : confirm != null ? host::resolveConfirmWidgetStyle : host::resolveSearchWidgetStyle;
        var promptBody = saveAs != null || confirm != null ? host.styles.windows().promptAlert() : host.styles.windows().searchBar();
        promptSurface = promptSurface.withTheme(controls.withSurface(promptBody, promptBody));
        var noticeSurface = footerParent.child(new Rect(0, promptTop - notification.height() - footerParent.bounds().y(),
            footerParent.bounds().width(), notification.height()));
        var statusSurface = document.child(new Rect(0, input.rows() - 1 - document.bounds().y(), document.bounds().width(), 1));
        var textLayout = new WindowTextPainter.Layout(statusSurface, promptSurface, noticeSurface);
        var documentId = TerminalEditorApp.documentId(input.context().activePresentation());
        var gitDeleted = input.context().activePresentation() instanceof DeletedGitFileTab missing ? missing : null;
        var deletedBanner = input.surface().logMode() ? null : gitDeleted == null ? host.deletedNotices.banner(documentId) : gitDeleted.banner();
        var externalBanner = input.surface().logMode() ? null : host.externalNoticeBanner(documentId);
        NoticeBanner.Placement deletedNotice = null;
        NoticeBanner.Placement externalNotice = null;
        int bannerRows = Math.max(0, input.rows() - 1 - top - prompt.height() - notification.height());
        int bannerBottom = promptTop - notification.height();
        boolean bannerEnabled = modal.isNone() && !tab.openFileMode && !input.menu().state().isOpen();
        if (deletedBanner != null && !windowPrompt) {
            int height = Math.min(deletedBanner.preferredHeight(documentPane.width()), bannerRows);
            var bannerSurface = document.child(new Rect(0,
                bannerBottom - height - document.bounds().y(), documentPane.width(), height));
            deletedNotice = deletedBanner.place(gitDeleted == null ? host.deletedNotices.scopeId(documentId) : gitDeleted.noticeScope, bannerSurface.bounds(),
                bannerSurface.clip(), bannerEnabled && (gitDeleted == null || !gitDeleted.restoring && gitDeleted.contextCurrent));
            bannerRows -= height;
            bannerBottom -= height;
        }
        if (externalBanner != null && !windowPrompt) {
            int height = Math.min(externalBanner.preferredHeight(documentPane.width()), bannerRows);
            var bannerSurface = document.child(new Rect(0,
                bannerBottom - height - document.bounds().y(), documentPane.width(), height));
            externalNotice = externalBanner.place(host.externalNotices.scopeId(documentId), bannerSurface.bounds(),
                bannerSurface.clip(), bannerEnabled && !host.externalNotices.busy(documentId)
                    && !input.surface().documentLocked() && !input.surface().windowIoBusy());
        }
        SaveAsBarView.Placement placedSave = null;
        ConfirmBarView.Placement placedConfirm = null;
        SearchBarView.Placement placedSearch = null;
        if (saveAs != null) {
            placedSave = saveAs.place(TerminalEditorApp.SAVE_AS_SCOPE_ID, promptSurface.bounds(), clip);
            placedSave.activate(focus.saveAsFocusManager);
        } else focus.saveAsFocusManager.deactivate(TerminalEditorApp.SAVE_AS_SCOPE_ID);
        if (confirm != null) {
            if (focus.confirmScopeId == null || !sameDialog(focus.confirmPromptState, modal)) {
                focus.confirmFocusManager.activeScopeId().ifPresent(focus.confirmFocusManager::deactivate);
                focus.confirmScopeId = new Object();
            }
            focus.confirmPromptState = modal;
            placedConfirm = confirm.place(focus.confirmScopeId, promptSurface.bounds(), clip);
            placedConfirm.activate(focus.confirmFocusManager);
        } else {
            focus.confirmFocusManager.activeScopeId().ifPresent(focus.confirmFocusManager::deactivate);
            focus.confirmPromptState = null; focus.confirmScopeId = null;
        }
        if (activeSearch != null && saveAs == null && confirm == null) {
            placedSearch = activeSearch.place(TerminalEditorApp.SEARCH_SCOPE_ID, promptSurface.bounds(), clip, document.bounds());
            placedSearch.activate(tab.searchFocusManager);
            if (tab.pendingSearchFocus != null) {
                tab.searchFocusManager.focus(placedSearch.focusScope(), tab.pendingSearchFocus);
                tab.pendingSearchFocus = null;
            }
            if (tab.searchEditorFocused) tab.searchFocusManager.clear(placedSearch.focusScope());
        } else if (!tab.searchMode && !tab.preview.searchVisible) tab.searchFocusManager.deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
        int inset = showTabs ? 2 : 0;
        return new Prepared(input, showTabs, top, new Rect(0, inset, input.cols(), Math.max(0, input.rows() - inset)),
            explorerSplit, documentPane, prompt, notification, placedSave, placedConfirm, placedSearch, textLayout, deletedNotice, externalNotice, pathBar,merge);
    }

    private static Result complete(Prepared prepared, Content content) {
        var input = prepared.input(); var host = input.host(); var tab = input.tab(); var focus = input.focus();
        var tabItems = host.toPresentationTabItems(input.context(), content.tabMatchFlags());
        var selected = tabItems.get(input.context().activePresentationIndex());
        var tabs = input.tabs().place(input, tabItems, prepared.showTabs(), prepared.documentPane());
        var menuItems = tabItems.stream().map(item -> new TopMenuView.TabItem(item.file(), item.dirty(),
            item.hasMatch(), item.searching(), item.awaitingAnswer(), item.qualifier())).toList();
        var menu = TopMenuView.buildForController(input.preferences(), menuItems,
            input.context().activePresentationIndex(), host.theme.label(), input.commands(), input.menu(), content.surface());
        var menuPlacement = menu.place(new Rect(0, 0, input.cols(), input.rows()), content.surface().reading(), selected.dirty());
        input.menu().adopt(menuPlacement.state());
        var topBar = menu.topBar(selected.file(), selected.dirty(), input.cols(), content.surface().reading());
        var picker = picker(prepared);
        var explorer = input.preferences().sidebar.place(prepared.explorerSplit(),
            new Rect(0, 0, input.cols(), input.rows()), input.modal().isNone() && !tab.openFileMode && !input.menu().state().isOpen());
        var page = host.activeHelpPage(input.modal().isHelpHints(), input.modal().isHelpLicenses(), input.modal().isHelpAuthor());
        var help = host.helpOverlayPlacement(input.rows(), input.cols(), page, prepared.dialogViewport().y());
        var format = input.modal().isDocumentFormat() && tab.formatDialog != null
            ? DocumentFormatDialogView.place(tab.formatDialog, prepared.dialogViewport(),
                DocumentFormatPolicy.apply(tab.formatDialog.purpose, content.surface()).allowed()) : null;
        var fileDialog = input.modal().isExplorerFiles() && focus.explorerDialog != null
            ? ExplorerFileDialogView.place(focus.explorerDialog, prepared.dialogViewport()) : null;
        var searchSettings = input.modal().isProjectSearchSettings() && input.preferences().searchSettingsDialog != null
            ? ProjectSearchSettingsDialog.place(input.preferences().searchSettingsDialog, prepared.dialogViewport()) : null;
        var notesDialog = input.modal().isNotesDialog() && input.preferences().notesDialog != null
            ? NotesDialogs.place(input.preferences().notesDialog, prepared.dialogViewport()) : null;
        Rect blocking = FrameComposition.Layers.prepareBlockingBounds(input.rows(), input.cols(),
            prepared.contentTopRow(), prepared.prompt().height(), prepared.saveAs() != null || prepared.confirm() != null,
            picker, help, format, fileDialog, prepared.textLayout().prompt().clip());
        if (searchSettings != null) blocking = searchSettings.bounds();
        var gitDialog = input.modal().isGitDialog() && input.preferences().gitDialog != null
            ? GitDialogs.place(input.preferences().gitDialog, prepared.dialogViewport()) : null;
        if (notesDialog != null) blocking = notesDialog.bounds();
        if (gitDialog != null) blocking = gitDialog.bounds();
        if (focus.blockingContentFocused) {
            boolean available = DialogCommandPolicy.mode(TerminalEditorApp.modalInputKind(input.modal(), tab.openFileMode)).permitsContentFocus()
                && content.bounds().width() > 0 && content.bounds().height() > 0 && !blocking.contains(content.bounds());
            if (available) {
                if (prepared.saveAs() != null) focus.saveAsFocusManager.clear(prepared.saveAs().focusScope());
                if (prepared.confirm() != null) focus.confirmFocusManager.clear(prepared.confirm().focusScope());
                if (help != null) focus.helpFocusManager.clear(help.focusScope());
            } else {
                focus.blockingContentFocused = false;
                if (prepared.saveAs() != null) DialogFocusTraversal.focusFirst(focus.saveAsFocusManager, prepared.saveAs().focusScope());
                else if (prepared.confirm() != null) DialogFocusTraversal.focusFirst(focus.confirmFocusManager, prepared.confirm().focusScope());
                else if (picker.visible()) {
                    tab.openFileTree.adopt(tab.openFileTree.state().cancelPointerInteraction());
                    picker.dialog().focusFirst(tab.openFileFocusState);
                } else if (help != null) DialogFocusTraversal.focusFirst(focus.helpFocusManager, help.focusScope());
            }
        }
        String status = content.status();
        tab.visibleNotice = new NoticePlacement(input.notice(), input.notice().message, prepared.textLayout().notification().bounds());
        if (tab.log != null && tab.log.history && !tab.log.browser.browsing())
            status = UiSymbols.label("Лог · история снимка · Ctrl+End — хвост · ") + status;
        var sidebar = input.preferences().sidebar;
        ProjectSearchPanel search = sidebar.content == SidebarState.Content.NOTE_SEARCH ? sidebar.notesSearch : sidebar.search;
        if (explorer != null && explorer.focused() && !explorer.headerFocused() && (sidebar.content == SidebarState.Content.SEARCH || sidebar.content == SidebarState.Content.NOTE_SEARCH)
            && search.focus.focused().orElse(null) == ProjectSearchPanel.Target.RESULTS
            && input.modal().isNone() && !tab.openFileMode && !input.menu().state().isOpen()) {
            String detail = ProjectSearchPresentation.selectionStatus(search);
            if (!detail.isEmpty()) status = detail;
        }
        if (explorer != null && explorer.focused() && !explorer.headerFocused() && sidebar.content == SidebarState.Content.GIT_BRANCHES
            && input.modal().isNone() && !tab.openFileMode && !input.menu().state().isOpen()) {
            String detail = sidebar.branches.selectionStatus(); if (!detail.isEmpty()) status = detail;
        }
        if (explorer != null && explorer.focused() && !explorer.headerFocused() && sidebar.content == SidebarState.Content.HISTORY
            && input.modal().isNone() && !tab.openFileMode && !input.menu().state().isOpen()) {
            String detail = sidebar.history.status(); if (!detail.isEmpty()) status = detail;
        }
        if (explorer != null && explorer.focused() && !explorer.headerFocused() && sidebar.content == SidebarState.Content.FOLDERS
            && input.modal().isNone() && !tab.openFileMode && !input.menu().state().isOpen()) {
            String detail = sidebar.gitTree.selectionStatus(sidebar.selectedEntry()); if (!detail.isEmpty()) status = detail;
        }
        return new Result(new FrameComposition.Surface(topBar, status, prepared.prompt(), prepared.notification(), prepared.textLayout(), prepared.deletedNotice(), prepared.externalNotice(), prepared.pathBar(),prepared.merge()),
            new FrameComposition.Layers(tabs, menuPlacement, prepared.saveAs() != null, prepared.saveAs(), prepared.confirm(),
                picker, help, format, focus.modalAttention.highlighted(), focus.blockingContentFocused, blocking, explorer, fileDialog, searchSettings, notesDialog, gitDialog), prepared.search());
    }

    private static ConfirmBarView confirmation(Input input, int rows, int cols) {
        var modal = input.modal(); var host = input.host();
        if (modal.isSaveOverwriteConfirm()) {
            var source = input.focus().overwriteApproval;
            var snapshot = input.focus().snapshotOverwriteApproval;
            boolean external = source != null && source.request().externalOverwrite()
                || snapshot != null && snapshot.request().externalOverwrite();
            return external ? host.buildExternalOverwriteConfirmBar(modal.pendingOverwritePath(), cols, rows)
                : host.buildOverwriteConfirmBar(modal.pendingOverwritePath(), cols, rows);
        }
        if (modal.isQuitConfirm()) {
            long snapshots = input.context().presentations().stream().filter(tab -> tab instanceof PreviewTab preview
                && preview.source() instanceof DocumentPreview.ClosedSnapshot frozen
                && (host.deletedNotices.hasUnsavedRemoval(TerminalEditorApp.documentId(tab))
                    || frozen.subject().unsavedExternalChanges())).count();
            if (snapshots > 0) return ConfirmBarView.responsive("Save unsaved documents, including " + snapshots + " preview draft(s)?",
                cols, rows, "Save All", "Discard All", true, "Cancel", host.confirmPolicy(modal).shortcuts());
            return host.buildQuitConfirmBar(input.context().tabs(), cols, rows);
        }
        if (modal.isSettingsConfirm()) return ConfirmBarView.responsive(
            "Unsupported settings. Replace invalid values with defaults?", cols, rows,
            "Fix", "Delete", true, "Later", host.confirmPolicy(modal).shortcuts());
        if (modal.isRecoveryConfirm()) return ConfirmBarView.responsive(host.buildRecoveryPrompt(input.recoveryEntryCount()), cols, rows,
            "Restore", "Delete", true, "Later", host.confirmPolicy(modal).shortcuts());
        if (modal.isCloseTabConfirm()) {
            if (input.context().activePresentation() instanceof PreviewTab preview && preview.source() instanceof DocumentPreview.ClosedSnapshot frozen) {
                var file = dev.tuink.storage.jvm.JvmDocumentStorage.pathOf(frozen.subject().binding().resource());
                var caption = host.deletedDraftCaption(preview);
                if (caption == null) caption = file;
                return ConfirmBarView.responsive(ConfirmPromptText.wrappingFileQuestion("Close draft: ", caption,
                    " ?", cols * Math.max(1, Math.min(8, rows - 4))), cols, rows, file == null ? "Save As" : "Save", "Discard", true, "Cancel",
                    host.confirmPolicy(modal).shortcuts());
            }
            return host.buildCloseTabConfirmBar(input.context().tabs(), modal.pendingCloseTabIndex(), cols, rows);
        }
        if (modal.isSaveUtf8Confirm() || modal.isOpenUtf16Confirm()) {
            boolean opening = modal.isOpenUtf16Confirm();
            String question = opening ? ConfirmPromptText.wrappingFileQuestion("Ambiguous: ", modal.pendingOpenPath(), " as UTF-16LE?",
                cols * Math.max(1, Math.min(8, rows - 4))) : "Save as UTF-8 without BOM?";
            return ConfirmBarView.responsive(question, cols, rows, opening ? "Open UTF-16LE" : "Save UTF-8", "Cancel", false, "Cancel", host.confirmPolicy(modal).shortcuts());
        }
        return null;
    }

    private static FrameComposition.OpenFile picker(Prepared prepared) {
        var input = prepared.input(); var tab = input.tab();
        if (!tab.openFileMode || !input.modal().isNone()) return FrameComposition.OpenFile.hidden();
        var tree = Objects.requireNonNull(tab.openFileTree, "Open-file mode requires an admitted tree controller");
        var viewport = prepared.dialogViewport();
        var layout = OpenFileDialogController.layoutForTerminal(input.rows(), input.cols(), viewport.y());
        int left = layout.left() + 2;
        var placedTree = tree.place(new Rect(left, layout.listStartRow(), Math.max(0, layout.right() - left), layout.listRows()), viewport,
            tab.openFileFocusState.focus() == OpenFileInputRouter.Focus.LIST && !input.focus().blockingContentFocused,
            !CompactDialogView.required(viewport.height(), viewport.width()));
        tab.openFileFocusState.synchronizeRoot(tree.root());
        var dialog = OpenFileDialogView.place(TerminalEditorApp.OPEN_FILE_SCOPE_ID, layout, placedTree,
            tree.showHiddenFiles(), viewport, tab.pickerNotice, tab.openFileFocusState.location(),
            tab.choosingFolder ? tab.openFileFocusState.selectedDirectory() : null);
        dialog.activate(tab.openFileFocusState);
        return new FrameComposition.OpenFile(PathPresentation.full(tree.root()), dialog, tab.openFileFocusState.focus());
    }

    private static boolean sameDialog(UiModalState a, UiModalState b) {
        return a == b || a != null && a.pendingCloseTabIndex() != b.pendingCloseTabIndex()
            && a.mode() == b.mode() && Objects.equals(a.targetViewId(), b.targetViewId())
            && Objects.equals(a.pendingOverwritePath(), b.pendingOverwritePath())
            && a.saveContinuation() == b.saveContinuation() && a.saveFormat() == b.saveFormat()
            && Objects.equals(a.pendingOpenPath(), b.pendingOpenPath());
    }
}
