package dev.tuink.tui.flow;

import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.TabInsertMode;
import dev.tuink.tui.style.UiStyles;
import dev.tuink.project.search.SearchPreferences;
import dev.tuink.editor.storage.ResourceMode;

public record AppSettings(
    boolean showTabBar,
    boolean wrapLines,
    boolean wrapWords,
    boolean readingMode,
    boolean confirmOnClose,
    boolean mouseMode,
    boolean highlightActiveGutter,
    boolean smartHomeEnd,
    boolean autoIndent,
    boolean autoPairs,
    boolean autoList,
    WhitespaceMode whitespaceMode,
    boolean syntaxHighlighting,
    boolean rainbowBrackets,
    boolean autoSelectionHighlight,
    boolean markdownOpenBothTabs,
    boolean markdownOpenInPreview,
    boolean markdownCodeHighlighting,
    GutterDiffMode gutterDiffMode,
    int tabWidth,
    TabInsertMode tabInsertMode,
    UiStyles.Theme theme,
    boolean rightClickClipboard,
    boolean markdownVisualCopy,
    boolean showFileHistoryNotifications,
    boolean showDocumentPath,
    SearchPreferences projectSearch,
    PalettePreferences palettes,
    boolean autoReloadUnmodifiedFiles,
    boolean dragSelectedText,
    ResourceMode resourceMode,
    int logAutoThresholdMiB,
    int logRefreshIntervalMs,
    boolean autoRefreshExplorer,
    boolean showHiddenExplorer,
    boolean notesMarkdownOpenBothTabs,
    boolean notesMarkdownOpenInPreview,
    boolean markdownReplaceTabOnToggle,
    boolean notesMarkdownReplaceTabOnToggle,
    boolean showExplorerSizes,
    DiffLayout diffLayout,
    boolean localHistory,
    TextViewPreferences textViews,
    GitPreferences git
) {
    public AppSettings {
        java.util.Objects.requireNonNull(whitespaceMode, "whitespaceMode");
        java.util.Objects.requireNonNull(git, "git");
        textViews = java.util.Objects.requireNonNull(textViews, "textViews");
        highlightActiveGutter = textViews.editor().activeLineNumber();
        autoSelectionHighlight = textViews.editor().selectionMatches();
        java.util.Objects.requireNonNull(diffLayout, "diffLayout");
        java.util.Objects.requireNonNull(projectSearch, "projectSearch");
        java.util.Objects.requireNonNull(palettes, "palettes");
        java.util.Objects.requireNonNull(resourceMode, "resourceMode");
        if (logAutoThresholdMiB != 0 && logAutoThresholdMiB != 100 && logAutoThresholdMiB != 250
            && logAutoThresholdMiB != 500 && logAutoThresholdMiB != 1000) {
            throw new IllegalArgumentException("Unsupported automatic Log mode threshold");
        }
        if (logRefreshIntervalMs != 100 && logRefreshIntervalMs != 250 && logRefreshIntervalMs != 500
            && logRefreshIntervalMs != 1000 && logRefreshIntervalMs != 2000) {
            throw new IllegalArgumentException("Unsupported Log mode refresh interval");
        }
    }

    public boolean visibleWhitespace() { return whitespaceMode != WhitespaceMode.OFF; }

    /** Compatibility with settings created before Git preferences were introduced. */
    public AppSettings(
        boolean showTabBar,
        boolean wrapLines,
        boolean wrapWords,
        boolean readingMode,
        boolean confirmOnClose,
        boolean mouseMode,
        boolean highlightActiveGutter,
        boolean smartHomeEnd,
        boolean autoIndent,
        boolean autoPairs,
        boolean autoList,
        boolean visibleWhitespace,
        boolean syntaxHighlighting,
        boolean rainbowBrackets,
        boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs,
        boolean markdownOpenInPreview,
        boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode,
        int tabWidth,
        TabInsertMode tabInsertMode,
        UiStyles.Theme theme,
        boolean rightClickClipboard,
        boolean markdownVisualCopy,
        boolean showFileHistoryNotifications,
        boolean showDocumentPath,
        SearchPreferences projectSearch,
        PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles,
        boolean dragSelectedText,
        ResourceMode resourceMode,
        int logAutoThresholdMiB,
        int logRefreshIntervalMs,
        boolean autoRefreshExplorer,
        boolean showHiddenExplorer,
        boolean notesMarkdownOpenBothTabs,
        boolean notesMarkdownOpenInPreview,
        boolean markdownReplaceTabOnToggle,
        boolean notesMarkdownReplaceTabOnToggle,
        boolean showExplorerSizes,
        DiffLayout diffLayout,
        boolean localHistory,
        TextViewPreferences textViews
    ) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, WhitespaceMode.fromVisible(visibleWhitespace), syntaxHighlighting,
            rainbowBrackets, autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview,
            markdownCodeHighlighting, gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard,
            markdownVisualCopy, showFileHistoryNotifications, showDocumentPath, projectSearch, palettes,
            autoReloadUnmodifiedFiles, dragSelectedText, resourceMode, logAutoThresholdMiB,
            logRefreshIntervalMs, autoRefreshExplorer, showHiddenExplorer, notesMarkdownOpenBothTabs,
            notesMarkdownOpenInPreview, markdownReplaceTabOnToggle, notesMarkdownReplaceTabOnToggle,
            showExplorerSizes, diffLayout, localHistory, textViews, GitPreferences.defaults());
    }

    public AppSettings(
        boolean showTabBar,
        boolean wrapLines,
        boolean wrapWords,
        boolean readingMode,
        boolean confirmOnClose,
        boolean mouseMode,
        boolean highlightActiveGutter,
        boolean smartHomeEnd,
        boolean autoIndent,
        boolean autoPairs,
        boolean autoList,
        boolean visibleWhitespace,
        boolean syntaxHighlighting,
        boolean rainbowBrackets,
        boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs,
        boolean markdownOpenInPreview,
        boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode,
        int tabWidth,
        TabInsertMode tabInsertMode,
        UiStyles.Theme theme,
        boolean rightClickClipboard,
        boolean markdownVisualCopy,
        boolean showFileHistoryNotifications,
        boolean showDocumentPath,
        SearchPreferences projectSearch,
        PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles,
        boolean dragSelectedText,
        ResourceMode resourceMode,
        int logAutoThresholdMiB,
        int logRefreshIntervalMs,
        boolean autoRefreshExplorer,
        boolean showHiddenExplorer,
        boolean notesMarkdownOpenBothTabs,
        boolean notesMarkdownOpenInPreview,
        boolean markdownReplaceTabOnToggle,
        boolean notesMarkdownReplaceTabOnToggle,
        boolean showExplorerSizes,
        DiffLayout diffLayout,
        boolean localHistory
    ) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose,
            mouseMode, highlightActiveGutter, smartHomeEnd, autoIndent, autoPairs,
            autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets, autoSelectionHighlight,
            markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting, gutterDiffMode, tabWidth,
            tabInsertMode, theme, rightClickClipboard, markdownVisualCopy, showFileHistoryNotifications,
            showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles, dragSelectedText,
            resourceMode, logAutoThresholdMiB, logRefreshIntervalMs, autoRefreshExplorer, showHiddenExplorer,
            notesMarkdownOpenBothTabs, notesMarkdownOpenInPreview, markdownReplaceTabOnToggle, notesMarkdownReplaceTabOnToggle, showExplorerSizes,
            diffLayout, localHistory,
            TextViewPreferences.fromLegacy(highlightActiveGutter, autoSelectionHighlight));
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath, SearchPreferences projectSearch, PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles, boolean dragSelectedText, ResourceMode resourceMode,
        int logAutoThresholdMiB, int logRefreshIntervalMs, boolean autoRefreshExplorer,
        boolean showHiddenExplorer,
        boolean notesMarkdownOpenBothTabs, boolean notesMarkdownOpenInPreview,
        boolean markdownReplaceTabOnToggle, boolean notesMarkdownReplaceTabOnToggle) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles,
            dragSelectedText, resourceMode, logAutoThresholdMiB, logRefreshIntervalMs, autoRefreshExplorer,
            showHiddenExplorer, notesMarkdownOpenBothTabs, notesMarkdownOpenInPreview, markdownReplaceTabOnToggle, notesMarkdownReplaceTabOnToggle, false, dev.tuink.tui.flow.DiffLayout.UNIFIED, false);
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath, SearchPreferences projectSearch, PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles, boolean dragSelectedText, ResourceMode resourceMode,
        int logAutoThresholdMiB, int logRefreshIntervalMs, boolean autoRefreshExplorer,
        boolean showHiddenExplorer,
        boolean notesMarkdownOpenBothTabs, boolean notesMarkdownOpenInPreview) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles,
            dragSelectedText, resourceMode, logAutoThresholdMiB, logRefreshIntervalMs, autoRefreshExplorer,
            showHiddenExplorer, notesMarkdownOpenBothTabs, notesMarkdownOpenInPreview, false, false);
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath, SearchPreferences projectSearch, PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles, boolean dragSelectedText, ResourceMode resourceMode,
        int logAutoThresholdMiB, int logRefreshIntervalMs, boolean autoRefreshExplorer,
        boolean showHiddenExplorer) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles,
            dragSelectedText, resourceMode, logAutoThresholdMiB, logRefreshIntervalMs, autoRefreshExplorer,
            showHiddenExplorer, markdownOpenBothTabs, markdownOpenInPreview);
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath, SearchPreferences projectSearch, PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles, boolean dragSelectedText, ResourceMode resourceMode,
        int logAutoThresholdMiB, int logRefreshIntervalMs, boolean autoRefreshExplorer) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles,
            dragSelectedText, resourceMode, logAutoThresholdMiB, logRefreshIntervalMs, autoRefreshExplorer, false);
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath, SearchPreferences projectSearch, PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles, boolean dragSelectedText, ResourceMode resourceMode) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles,
            dragSelectedText, resourceMode, 0, 250, true);
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath, SearchPreferences projectSearch, PalettePreferences palettes,
        boolean autoReloadUnmodifiedFiles, boolean dragSelectedText) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, projectSearch, palettes, autoReloadUnmodifiedFiles,
            dragSelectedText, ResourceMode.AUTO);
    }

    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications,
        boolean showDocumentPath) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode, highlightActiveGutter,
            smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace, syntaxHighlighting, rainbowBrackets,
            autoSelectionHighlight, markdownOpenBothTabs, markdownOpenInPreview, markdownCodeHighlighting,
            gutterDiffMode, tabWidth, tabInsertMode, theme, rightClickClipboard, markdownVisualCopy,
            showFileHistoryNotifications, showDocumentPath, SearchPreferences.defaults(), PalettePreferences.defaults(), true, false);
    }
    public AppSettings(boolean showTabBar, boolean wrapLines, boolean wrapWords, boolean readingMode,
        boolean confirmOnClose, boolean mouseMode, boolean highlightActiveGutter, boolean smartHomeEnd,
        boolean autoIndent, boolean autoPairs, boolean autoList, boolean visibleWhitespace,
        boolean syntaxHighlighting, boolean rainbowBrackets, boolean autoSelectionHighlight,
        boolean markdownOpenBothTabs, boolean markdownOpenInPreview, boolean markdownCodeHighlighting,
        GutterDiffMode gutterDiffMode, int tabWidth, TabInsertMode tabInsertMode, UiStyles.Theme theme,
        boolean rightClickClipboard, boolean markdownVisualCopy, boolean showFileHistoryNotifications) {
        this(showTabBar, wrapLines, wrapWords, readingMode, confirmOnClose, mouseMode,
            highlightActiveGutter, smartHomeEnd, autoIndent, autoPairs, autoList, visibleWhitespace,
            syntaxHighlighting, rainbowBrackets, autoSelectionHighlight, markdownOpenBothTabs,
            markdownOpenInPreview, markdownCodeHighlighting, gutterDiffMode, tabWidth, tabInsertMode,
            theme, rightClickClipboard, markdownVisualCopy, showFileHistoryNotifications, true);
    }

    public static AppSettings defaults() {
        return new AppSettings(
            true,
            false,
            true,
            false,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            false,
            false,
            false,
            GutterDiffMode.MYERS,
            4,
            TabInsertMode.AUTO,
            UiStyles.Theme.CYAN,
            false,
            false,
            true
        );
    }
}
