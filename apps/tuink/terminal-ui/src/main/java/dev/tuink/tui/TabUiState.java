package dev.tuink.tui;

import dev.tuiframe.explorer.Explorer;

import dev.tuiframe.explorer.file.FileTreeModel;
import dev.tuink.tui.flow.ConfirmChoice;
import dev.tuink.tui.flow.SearchFocus;
import dev.tuink.tui.flow.UiModalState;
import dev.tuink.tui.ui.SaveAsBarView;
import dev.tuink.tui.ui.HelpPage;
import dev.tuiframe.widget.DialogAttention;
import dev.tuiframe.widget.FocusManager;
import dev.tuiframe.widget.ListView;
import dev.tuiframe.widget.TextField;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Objects;

/** Retained controls, dialog state, and Help reflow anchor for one terminal view. */
final class TabUiState implements AutoCloseable {
    dev.tuink.editor.language.LanguageId contentLanguage = dev.tuink.editor.language.LanguageId.UNKNOWN;
    GitMergeView merge;
    final GitBlameState blame=new GitBlameState();
    MarkdownPreviewState preview = new MarkdownPreviewState();
    PreviewTab replacingPreview;
    long presentationGeneration;
    PartialViewState partialView;
    LogModeController log;
    TerminalEditorApp.NotificationState logNotification;
    WindowChrome.NoticePlacement visibleNotice;
    TextField searchQueryInput;
    TextField searchReplaceInput;
    TextField saveAsInput;
    // Keep refusals with their fields. A notification can disappear before the next queued command.
    final EnumSet<SearchFocus> rejectedSearchFields = EnumSet.noneOf(SearchFocus.class);
    boolean filenameRejected;
    SearchController.SearchUiOptions searchUi = SearchController.SearchUiOptions.DEFAULT;
    SearchResultTarget searchResultTarget;
    long searchResultNavigationRevision = -1;
    final dev.tuiframe.widget.DropDown<dev.tuink.editor.search.SearchOptions.MatchMode> searchModes =
        dev.tuink.tui.ui.SearchControls.modes(dev.tuink.editor.search.SearchOptions.MatchMode.SUBSTRING);
    boolean searchMode;
    boolean projectionSearch;
    boolean searchEditorFocused;
    SearchFocus pendingSearchFocus;
    UiModalState modalState = UiModalState.none();
    SaveWorkflow.OverwriteApproval overwriteApproval;
    SnapshotSaveWorkflow.OverwriteApproval snapshotOverwriteApproval;
    long filenameRevision;
    boolean openFileMode;
    boolean choosingFolder;
    DocumentFormatDialogView.State formatDialog;
    ExplorerFileDialogView.State explorerDialog;
    dev.tuink.editor.storage.DocumentOpenMode pickerOpenMode = dev.tuink.editor.storage.DocumentOpenMode.DETECT;
    FilePickerOpenWorkflow.Notice pickerNotice;
    FileTreeModel.DirectoryFailure lastPickerDirectoryFailure;
    final OpenFileDialogView.FocusState openFileFocusState = new OpenFileDialogView.FocusState();
    Explorer openFileTree;
    private boolean pickerShowsHiddenFiles;
    FilePickerOpenWorkflow.OpenRequest pendingOpen;
    FilePickerOpenWorkflow.Result deferredOpenResult;
    FilePickerOpenWorkflow.Result announcedOpenResult;
    FileOpenContext deferredOpenContext;
    FileOpenContext encodingOpenContext;
    final SearchPresentation searchPresentation = new SearchPresentation();
    String reportedSearchError = "";
    Object blockingFocusOwner;
    boolean blockingContentFocused;
    UiModalState confirmPromptState;
    Object confirmScopeId;
    final FocusManager<SearchFocus> searchFocusManager = new FocusManager<>();
    final FocusManager<ConfirmChoice> confirmFocusManager = new FocusManager<>();
    final FocusManager<SaveAsBarView.Target> saveAsFocusManager = new FocusManager<>();
    final FocusManager<HelpOverlayInputRouter.Target> helpFocusManager = new FocusManager<>();
    HelpPage helpScrollPage;
    ListView.State helpScrollState = ListView.State.initial();
    ListView.WrappedText helpText;
    HelpPage helpTextPage;
    TerminalEditorApp.HelpOverlayPlacement helpOverlayCache;
    final DialogAttention modalAttention = new DialogAttention();
    TerminalEditorApp.NotificationState notification;
    boolean closed;

    TabUiState() {
        this(new TextField(TextField.PastePolicy.PRESERVE_TABS),
            new TextField(TextField.PastePolicy.PRESERVE_TABS),
            new TextField(TextField.PastePolicy.PRESERVE_TABS));
    }

    TabUiState(TextField searchQueryInput, TextField searchReplaceInput, TextField saveAsInput) {
        bindInputs(searchQueryInput, searchReplaceInput, saveAsInput);
    }

    /** Initial composition may supply existing controls used by its host and fixtures. */
    void bindInputs(TextField searchQueryInput, TextField searchReplaceInput, TextField saveAsInput) {
        this.searchQueryInput = Objects.requireNonNull(searchQueryInput, "searchQueryInput");
        this.searchReplaceInput = Objects.requireNonNull(searchReplaceInput, "searchReplaceInput");
        this.saveAsInput = Objects.requireNonNull(saveAsInput, "saveAsInput");
    }

    boolean hasSearch() { return searchMode || projectionSearch || preview.searchVisible || !preview.searchQuery.isEmpty(); }

    boolean awaitingAnswer() { return openFileMode || !modalState.isNone(); }

    void showPicker(Path root, boolean folder, boolean autoRefresh) {
        if (openFileTree == null) {
            openFileTree = Explorer.filePicker(root, new FileTreeModel.ListingOptions(pickerShowsHiddenFiles, autoRefresh));
        } else openFileTree.setRoot(root);
        openFileMode = true;
        choosingFolder = folder;
        pickerNotice = null;
        lastPickerDirectoryFailure = null;
        if (folder) openFileFocusState.resetLocation(openFileTree.root());
        openFileFocusState.focus(OpenFileInputRouter.Focus.LIST);
    }

    /** A parked dialog or a pending retry keeps its selection without watching the directory. */
    void synchronizePicker(boolean observe, boolean opening) {
        if (openFileTree == null) return;
        if (!openFileMode && !opening && deferredOpenResult == null && encodingOpenContext == null) {
            closePickerTree();
        } else {
            openFileTree.setAutoRefresh(openFileMode && observe);
        }
    }

    private void closePickerTree() {
        if (openFileTree == null) return;
        pickerShowsHiddenFiles = openFileTree.showHiddenFiles();
        openFileTree.close();
        openFileTree = null;
    }

    /** Move an existing paired Preview's retained view into its single-slot editing owner. */
    void adoptPreviewState(TabUiState previous) {
        if (previous == this) return;
        var detached = new MarkdownPreviewState();
        preview.close(); preview = previous.preview; previous.preview = detached;
    }

    void closeLog() {
        var old = log;
        log = null;
        logNotification = null;
        if (old != null) old.close();
    }

    /** Retiring a view abandons its reads and prompts while document writes keep their own lifetime. */
    @Override public void close() {
        if (closed) return;
        closed = true;
        merge=null;
        searchResultTarget = null;
        replacingPreview = null;
        closeLog();
        if (partialView != null) { partialView.close(); partialView = null; }
        searchPresentation.close();
        preview.close();
        try {
            if (pendingOpen != null) pendingOpen.cancel();
            if (overwriteApproval != null) {
                overwriteApproval.request().session().document().io().cancel(overwriteApproval.inspection());
            }
            if (snapshotOverwriteApproval != null) {
                snapshotOverwriteApproval.request().owner().subject().io().cancel(snapshotOverwriteApproval.inspection());
            }
        } finally {
            pendingOpen = null;
            overwriteApproval = null;
            snapshotOverwriteApproval = null;
            deferredOpenResult = null;
            announcedOpenResult = null;
            deferredOpenContext = null;
            encodingOpenContext = null;
            closePickerTree();
        }
    }
}
