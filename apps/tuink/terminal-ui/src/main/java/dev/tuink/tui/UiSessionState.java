package dev.tuink.tui;

import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.TabInsertMode;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.flow.TextViewPreferences;
import dev.tuink.tui.style.UiStyles;
import dev.tuink.project.search.SearchPreferences;
import dev.tuink.editor.storage.ResourceMode;

final class UiSessionState {
    dev.tuink.project.git.RepositoryMerge.State gitMergeState;
    dev.tuink.project.git.RepositoryStash.Catalog gitStashes;
    boolean gitStashSelected;
    boolean gitSubmoduleSelected;
    boolean gitMergeCanResolve,gitMergeView,gitMergeConflict,gitMergeCurrent,gitMergeIncoming,gitMergeSaved;
    int gitMergeBlocks;
    GitMergeView.Layout gitMergeLayout=GitMergeView.Layout.AUTO;
    final ProjectContext project = new ProjectContext();
    dev.tuiframe.explorer.file.ExplorerFileService fileService = new dev.tuiframe.explorer.file.ExplorerFileService();
    dev.tuiframe.explorer.file.ExplorerOperations fileOperations = newFileOperations(fileService);
    final SidebarState sidebar = new SidebarState(project, () -> fileOperations);

    void openProject(java.nio.file.Path root) {
        project.open(root);
        fileService = new dev.tuiframe.explorer.file.ExplorerFileService();
        fileOperations = newFileOperations(fileService);
        fileOperations.setProtectedRoot(project.root());
        sidebar.open(autoRefreshExplorerSetting);
    }

    private static dev.tuiframe.explorer.file.ExplorerOperations newFileOperations(dev.tuiframe.explorer.file.ExplorerFileService service) {
        return new dev.tuiframe.explorer.file.ExplorerOperations(
            dev.tuiframe.explorer.file.ExplorerOperations.Access.MANAGE_FILES,
            service);
    }
    SearchPreferences searchPreferences = SearchPreferences.defaults();
    ProjectSearchSettingsDialog.State searchSettingsDialog;
    NotesDialogs.State notesDialog;
    GitDialogs.State gitDialog;
    boolean notesAvailable, notesAutomatic;
    boolean gitAvailable, fileHistoryAvailable;
    boolean deletedFileAvailable, deletedFileRestoreEnabled, deletedWarningAvailable;
    boolean gitFileHistoryAvailable;
    GitSelectionActions.Menu gitSelection = GitSelectionActions.Menu.EMPTY;
    boolean gitWriteBusy;
    boolean gitRemoteEditable;
    boolean gitBlameAvailable,gitBlameEnabled,gitBlameLineAvailable,gitBlamePreviousAvailable;
    boolean gitHistoryFiltersActive;
    dev.tuink.workbench.git.RepositoryOperationSession.View gitOperation = dev.tuink.workbench.git.RepositoryOperationSession.View.EMPTY;
    dev.tuink.tui.flow.GitPreferences gitPreferences = dev.tuink.tui.flow.GitPreferences.defaults();
    String gitSettingsRepository;
    boolean localHistorySetting;
    TextViewPreferences textViews = TextViewPreferences.defaults();
    boolean showTabBarSetting;
    boolean showDocumentPathSetting = true;
    boolean wrapLinesSetting;
    boolean wrapWordsSetting;
    boolean readingModeSetting;
    boolean confirmOnCloseSetting;
    boolean mouseModeSetting;
    boolean autoReloadUnmodifiedFilesSetting = true;
    boolean autoRefreshExplorerSetting = true;
    boolean dragSelectedTextSetting;
    boolean showHiddenExplorerSetting;
    boolean showExplorerSizesSetting;
    dev.tuink.tui.flow.DiffLayout diffLayoutSetting = dev.tuink.tui.flow.DiffLayout.UNIFIED;
    ResourceMode resourceModeSetting = ResourceMode.AUTO;
    int logAutoThresholdMiBSetting;
    int logRefreshIntervalMsSetting = 250;
    boolean rightClickClipboardSetting;
    boolean highlightActiveGutterSetting;
    boolean smartHomeEndSetting;
    boolean autoIndentSetting;
    boolean autoPairsSetting;
    boolean autoListSetting;
    dev.tuink.tui.flow.WhitespaceMode whitespaceModeSetting = dev.tuink.tui.flow.WhitespaceMode.OFF;
    boolean syntaxHighlightingSetting;
    boolean rainbowBracketsSetting;
    boolean autoSelectionHighlightSetting;
    boolean markdownOpenBothTabsSetting;
    boolean markdownOpenInPreviewSetting;
    boolean notesMarkdownOpenBothTabsSetting;
    boolean notesMarkdownOpenInPreviewSetting;
    boolean markdownReplaceTabOnToggleSetting;
    boolean notesMarkdownReplaceTabOnToggleSetting;
    boolean markdownCodeHighlightingSetting;
    boolean markdownVisualCopySetting;
    boolean showFileHistoryNotificationsSetting = true;
    GutterDiffMode gutterDiffModeSetting;
    int tabWidthSetting;
    TabInsertMode tabInsertModeSetting;

    TextViewPreferences.Options textOptions(TextViewPreferences.View view) {
        var options = textViews.forView(view);
        return view == TextViewPreferences.View.EDITOR ? options
            .with(TextViewPreferences.Feature.ACTIVE_LINE_NUMBER, highlightActiveGutterSetting)
            .with(TextViewPreferences.Feature.SELECTION_MATCHES, autoSelectionHighlightSetting) : options;
    }

    void toggleTextOption(TextViewPreferences.View view, TextViewPreferences.Feature feature) {
        textViews = textViews.with(view, textOptions(view).toggle(feature));
        highlightActiveGutterSetting = textViews.editor().activeLineNumber();
        autoSelectionHighlightSetting = textViews.editor().selectionMatches();
    }

    AppSettings settingsSnapshot(UiStyles.Theme theme) {
        return new AppSettings(showTabBarSetting, wrapLinesSetting, wrapWordsSetting,
            readingModeSetting, confirmOnCloseSetting, mouseModeSetting, highlightActiveGutterSetting,
            smartHomeEndSetting, autoIndentSetting, autoPairsSetting, autoListSetting,
            whitespaceModeSetting, syntaxHighlightingSetting, rainbowBracketsSetting,
            autoSelectionHighlightSetting, markdownOpenBothTabsSetting, markdownOpenInPreviewSetting,
            markdownCodeHighlightingSetting,
            gutterDiffModeSetting, tabWidthSetting,
            tabInsertModeSetting, theme, rightClickClipboardSetting, markdownVisualCopySetting,
            showFileHistoryNotificationsSetting, showDocumentPathSetting, searchPreferences, sidebar.preferences(),
            autoReloadUnmodifiedFilesSetting, dragSelectedTextSetting, resourceModeSetting,
            logAutoThresholdMiBSetting, logRefreshIntervalMsSetting, autoRefreshExplorerSetting,
            showHiddenExplorerSetting,
            notesMarkdownOpenBothTabsSetting, notesMarkdownOpenInPreviewSetting,
            markdownReplaceTabOnToggleSetting, notesMarkdownReplaceTabOnToggleSetting, showExplorerSizesSetting, diffLayoutSetting, localHistorySetting, textViews.with(TextViewPreferences.View.EDITOR, textOptions(TextViewPreferences.View.EDITOR)), gitPreferences);
    }

    static UiSessionState from(AppSettings settings) {
        UiSessionState state = new UiSessionState();
        state.apply(settings);
        return state;
    }

    void apply(AppSettings settings) {
        gitPreferences = settings.git();
        textViews = settings.textViews();
        sidebar.defaults(settings.palettes());
        if (notesAvailable) sidebar.notesAutomatic(notesAutomatic);
        searchPreferences = settings.projectSearch();
        sidebar.search.defaults(searchPreferences);
        sidebar.notesSearch.defaults(searchPreferences);
        showTabBarSetting = settings.showTabBar();
        showDocumentPathSetting = settings.showDocumentPath();
        wrapLinesSetting = settings.wrapLines();
        wrapWordsSetting = settings.wrapWords();
        readingModeSetting = settings.readingMode();
        confirmOnCloseSetting = settings.confirmOnClose();
        mouseModeSetting = settings.mouseMode();
        autoReloadUnmodifiedFilesSetting = settings.autoReloadUnmodifiedFiles();
        autoRefreshExplorerSetting = settings.autoRefreshExplorer();
        dragSelectedTextSetting = settings.dragSelectedText();
        showHiddenExplorerSetting = settings.showHiddenExplorer();
        sidebar.showHiddenFiles(showHiddenExplorerSetting);
        diffLayoutSetting = settings.diffLayout();
        localHistorySetting = settings.localHistory();
        showExplorerSizesSetting = settings.showExplorerSizes();
        sidebar.showCompactSizes(showExplorerSizesSetting);
        resourceModeSetting = settings.resourceMode();
        logAutoThresholdMiBSetting = settings.logAutoThresholdMiB();
        logRefreshIntervalMsSetting = settings.logRefreshIntervalMs();
        rightClickClipboardSetting = settings.rightClickClipboard();
        highlightActiveGutterSetting = settings.highlightActiveGutter();
        smartHomeEndSetting = settings.smartHomeEnd();
        autoIndentSetting = settings.autoIndent();
        autoPairsSetting = settings.autoPairs();
        autoListSetting = settings.autoList();
        whitespaceModeSetting = settings.whitespaceMode();
        syntaxHighlightingSetting = settings.syntaxHighlighting();
        rainbowBracketsSetting = settings.rainbowBrackets();
        autoSelectionHighlightSetting = settings.autoSelectionHighlight();
        markdownOpenBothTabsSetting = settings.markdownOpenBothTabs();
        markdownOpenInPreviewSetting = settings.markdownOpenInPreview();
        notesMarkdownOpenBothTabsSetting = settings.notesMarkdownOpenBothTabs();
        notesMarkdownOpenInPreviewSetting = settings.notesMarkdownOpenInPreview();
        markdownReplaceTabOnToggleSetting = settings.markdownReplaceTabOnToggle();
        notesMarkdownReplaceTabOnToggleSetting = settings.notesMarkdownReplaceTabOnToggle();
        markdownCodeHighlightingSetting = settings.markdownCodeHighlighting();
        markdownVisualCopySetting = settings.markdownVisualCopy();
        showFileHistoryNotificationsSetting = settings.showFileHistoryNotifications();
        gutterDiffModeSetting = settings.gutterDiffMode();
        tabWidthSetting = settings.tabWidth();
        tabInsertModeSetting = settings.tabInsertMode();
    }
}
