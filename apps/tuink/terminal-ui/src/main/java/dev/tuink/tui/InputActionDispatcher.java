package dev.tuink.tui;

import static dev.tuink.tui.command.TuinkCommand.MENU_EDIT;
import static dev.tuink.tui.command.TuinkCommand.MENU_FILE;
import static dev.tuink.tui.command.TuinkCommand.MENU_HELP;
import static dev.tuink.tui.command.TuinkCommand.MENU_SETTINGS;
import static dev.tuink.tui.command.TuinkCommand.MENU_TABS;
import static dev.tuink.tui.command.TuinkCommand.MENU_VIEW;

import dev.tuink.core.EditorEngine;
import dev.tuink.core.ClipboardLimitException;
import dev.tuink.core.DocumentEditLimitException;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.TabInsertMode;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.render.EditorViewNavigation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.ui.ViewportController.CursorPolicy;
import dev.tuink.core.Position;
import java.util.Objects;
import java.util.function.Consumer;

final class InputActionDispatcher {
    private InputActionDispatcher() {
    }

    static DispatchResult dispatchDocument(TuinkCommand command, UiSessionState ui, DispatchContext ctx) {
        DocumentInteraction before = DocumentInteraction.capture(ctx.engine());
        DispatchResult result;
        try {
            result = execute(command, ui, ctx);
        } catch (DocumentEditLimitException limit) {
            result = DispatchResult.handled(limit.getMessage(), StatusLevel.ERROR);
        }
        return result.handled() && before.changed(ctx.engine())
            && result.viewportPolicy() == CursorPolicy.PRESERVE
            ? result.withViewportPolicy(CursorPolicy.FOLLOW_CURSOR) : result;
    }

    /** Application preferences and menu intents shared by source and engine-free presentations. */
    static DispatchResult dispatchUi(TuinkCommand command, UiSessionState ui, ActiveSurface surface, TopMenuController topMenu,
        Consumer<Boolean> mouseTrackingController, Runnable onWrapEnabled) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(ui, "ui");
        Objects.requireNonNull(mouseTrackingController, "mouseTrackingController");
        Objects.requireNonNull(onWrapEnabled, "onWrapEnabled");
        String statusMessage;
        switch (command) {
            case MENU_GIT -> {
                if (ui.gitAvailable || ui.gitFileHistoryAvailable || ui.gitOperation.available()) Objects.requireNonNull(topMenu, "topMenu")
                    .openFor(CommandInvocation.of(TuinkCommand.MENU_GIT.id()));
                return DispatchResult.handled(null);
            }
            case MENU_NOTES -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(TuinkCommand.MENU_NOTES.id()));
                return DispatchResult.handled(null);
            }
            case MENU_EXPLORER -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(TuinkCommand.MENU_EXPLORER.id()));
                return DispatchResult.handled(null);
            }
            case MENU_EDIT -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(MENU_EDIT.id()));
                return DispatchResult.handled(null);
            }
            case MENU_TABS -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(MENU_TABS.id()));
                return DispatchResult.handled(null);
            }
            case MENU_VIEW -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(MENU_VIEW.id()));
                return DispatchResult.handled(null);
            }
            case MENU_HELP -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(MENU_HELP.id()));
                return DispatchResult.handled(null);
            }
            case MENU_FILE -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(MENU_FILE.id()));
                return DispatchResult.handled(null);
            }
            case MENU_SETTINGS -> {
                Objects.requireNonNull(topMenu, "topMenu").openFor(CommandInvocation.of(MENU_SETTINGS.id()));
                return DispatchResult.handled(null);
            }
            case VIEW_PALETTES_SINGLE, VIEW_PALETTES_EQUAL, VIEW_PALETTES_CUSTOM -> {
                ui.sidebar.layout(switch (command) {
                    case VIEW_PALETTES_SINGLE -> dev.tuink.tui.flow.PalettePreferences.Layout.SINGLE;
                    case VIEW_PALETTES_EQUAL -> dev.tuink.tui.flow.PalettePreferences.Layout.EQUAL;
                    default -> dev.tuink.tui.flow.PalettePreferences.Layout.CUSTOM;
                });
                return DispatchResult.handled("Palette layout: " + ui.sidebar.layout().label());
            }
            case SETTINGS_TOGGLE_LOCAL_HISTORY -> {
                ui.localHistorySetting = !ui.localHistorySetting;
                return DispatchResult.handled(ui.localHistorySetting ? "Session local history enabled" : "Session local history disabled; snapshots released");
            }
            case VIEW_DIFF_UNIFIED, VIEW_DIFF_PARALLEL -> {
                ui.diffLayoutSetting = command == TuinkCommand.VIEW_DIFF_UNIFIED
                    ? dev.tuink.tui.flow.DiffLayout.UNIFIED : dev.tuink.tui.flow.DiffLayout.PARALLEL;
                return DispatchResult.handled("Diff layout: " + ui.diffLayoutSetting);
            }
            case VIEW_TOGGLE_TAB_BAR -> {
                ui.showTabBarSetting = !ui.showTabBarSetting;
                statusMessage = ui.showTabBarSetting ? "Tab bar shown" : "Tab bar hidden";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_TOGGLE_DOCUMENT_PATH -> {
                ui.showDocumentPathSetting = !ui.showDocumentPathSetting;
                return DispatchResult.handled(ui.showDocumentPathSetting ? "Document path shown" : "Document path hidden");
            }
            case VIEW_TOGGLE_LINE_WRAP -> {
                ui.wrapLinesSetting = !ui.wrapLinesSetting;
                if (ui.wrapLinesSetting) {
                    onWrapEnabled.run();
                }
                statusMessage = ui.wrapLinesSetting ? "Wrap lines enabled" : "Wrap lines disabled";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_TOGGLE_WORD_WRAP -> {
                ui.wrapWordsSetting = !ui.wrapWordsSetting;
                statusMessage = ui.wrapWordsSetting ? "Word wrap enabled" : "Word wrap disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_READING_MODE -> {
                ui.readingModeSetting = !ui.readingModeSetting;
                statusMessage = ui.readingModeSetting ? "Reading mode enabled" : "Reading mode disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS -> {
                ui.markdownOpenBothTabsSetting = !ui.markdownOpenBothTabsSetting;
                return DispatchResult.handled(ui.markdownOpenBothTabsSetting
                    ? "Markdown opens both Source and Preview tabs" : "Markdown opens one tab");
            }
            case SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW -> {
                ui.markdownOpenInPreviewSetting = !ui.markdownOpenInPreviewSetting;
                return DispatchResult.handled(ui.markdownOpenInPreviewSetting
                    ? "Markdown opens in Preview" : "Markdown opens in Source");
            }
            case NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS -> {
                ui.notesMarkdownOpenBothTabsSetting = !ui.notesMarkdownOpenBothTabsSetting;
                return DispatchResult.handled(ui.notesMarkdownOpenBothTabsSetting
                    ? "Notes open both Source and Preview tabs" : "Notes open one Markdown tab");
            }
            case NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW -> {
                ui.notesMarkdownOpenInPreviewSetting = !ui.notesMarkdownOpenInPreviewSetting;
                return DispatchResult.handled(ui.notesMarkdownOpenInPreviewSetting
                    ? "Notes open in Preview" : "Notes open in Source");
            }
            case SETTINGS_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE -> {
                ui.markdownReplaceTabOnToggleSetting = !ui.markdownReplaceTabOnToggleSetting;
                return DispatchResult.handled(ui.markdownReplaceTabOnToggleSetting
                    ? "Markdown Ctrl+P replaces the current tab" : "Markdown Ctrl+P uses paired tabs");
            }
            case NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE -> {
                ui.notesMarkdownReplaceTabOnToggleSetting = !ui.notesMarkdownReplaceTabOnToggleSetting;
                return DispatchResult.handled(ui.notesMarkdownReplaceTabOnToggleSetting
                    ? "Notes Ctrl+P replaces the current tab" : "Notes Ctrl+P uses paired tabs");
            }
            case SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX -> {
                var availability = surface.availability(command);
                if (!availability.enabled()) return DispatchResult.handled(availability.reason(), StatusLevel.WARNING);
                ui.markdownCodeHighlightingSetting = !ui.markdownCodeHighlightingSetting;
                return DispatchResult.handled(ui.markdownCodeHighlightingSetting
                    ? "Markdown Source code syntax highlighting enabled" : "Markdown Source code syntax highlighting disabled");
            }
            case SETTINGS_TOGGLE_CONFIRM_ON_CLOSE -> {
                ui.confirmOnCloseSetting = !ui.confirmOnCloseSetting;
                statusMessage = ui.confirmOnCloseSetting
                    ? "Confirm on close enabled"
                    : "Confirm on close disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_MARKDOWN_VISUAL_COPY -> {
                ui.markdownVisualCopySetting = !ui.markdownVisualCopySetting;
                return DispatchResult.handled(ui.markdownVisualCopySetting
                    ? "Markdown visual copy enabled" : "Markdown visual copy disabled");
            }
            case SETTINGS_TOGGLE_FILE_HISTORY_NOTIFICATIONS -> {
                ui.showFileHistoryNotificationsSetting = !ui.showFileHistoryNotificationsSetting;
                if (!ui.showFileHistoryNotificationsSetting && ui.sidebar.tree != null) ui.sidebar.tree.clearHistoryNotice();
                return DispatchResult.handled(ui.showFileHistoryNotificationsSetting
                    ? "File Undo/Redo notifications enabled" : "File Undo/Redo notifications disabled");
            }
            case SETTINGS_TOGGLE_RIGHT_CLICK_CLIPBOARD -> {
                ui.rightClickClipboardSetting = !ui.rightClickClipboardSetting;
                return DispatchResult.handled(ui.rightClickClipboardSetting
                    ? "Right-click copy/paste enabled" : "Right-click copy/paste disabled");
            }
            case SETTINGS_TOGGLE_AUTO_RELOAD_UNMODIFIED -> {
                ui.autoReloadUnmodifiedFilesSetting = !ui.autoReloadUnmodifiedFilesSetting;
                return DispatchResult.handled(ui.autoReloadUnmodifiedFilesSetting
                    ? "Automatic reload of unmodified files enabled" : "Automatic reload of unmodified files disabled");
            }
            case SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER -> {
                ui.autoRefreshExplorerSetting = !ui.autoRefreshExplorerSetting;
                return DispatchResult.handled(ui.autoRefreshExplorerSetting
                    ? "Automatic explorer refresh enabled (once per second)" : "Automatic explorer refresh disabled");
            }
            case SETTINGS_TOGGLE_DRAG_SELECTED_TEXT -> {
                ui.dragSelectedTextSetting = !ui.dragSelectedTextSetting;
                return DispatchResult.handled(ui.dragSelectedTextSetting
                    ? "Moving selected text with the mouse enabled" : "Moving selected text with the mouse disabled");
            }
            case SETTINGS_TOGGLE_MOUSE -> {
                if (!surface.mouseAvailable()) {
                    return DispatchResult.handled(
                        "Mouse mode is unavailable in this terminal",
                        StatusLevel.WARNING
                    );
                }
                ui.mouseModeSetting = !ui.mouseModeSetting;
                mouseTrackingController.accept(ui.mouseModeSetting);
                if (ui.mouseModeSetting) {
                    return DispatchResult.handled("Mouse mode enabled");
                }
                return DispatchResult.handled(
                    "Mouse mode disabled. Press Alt+S to open Settings and re-enable mouse.",
                    StatusLevel.ERROR
                );
            }
            case VIEW_TOGGLE_ACTIVE_GUTTER -> {
                ui.toggleTextOption(dev.tuink.tui.flow.TextViewPreferences.View.EDITOR, dev.tuink.tui.flow.TextViewPreferences.Feature.ACTIVE_LINE_NUMBER);
                statusMessage = ui.highlightActiveGutterSetting
                    ? "Current line number highlight enabled"
                    : "Current line number highlight disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_SMART_HOME_END -> {
                ui.smartHomeEndSetting = !ui.smartHomeEndSetting;
                statusMessage = ui.smartHomeEndSetting
                    ? "Smart Home/End enabled"
                    : "Smart Home/End disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_AUTO_INDENT -> {
                ui.autoIndentSetting = !ui.autoIndentSetting;
                statusMessage = ui.autoIndentSetting
                    ? "Auto indent enabled"
                    : "Auto indent disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_AUTO_PAIRS -> {
                ui.autoPairsSetting = !ui.autoPairsSetting;
                statusMessage = ui.autoPairsSetting
                    ? "Autopairs enabled"
                    : "Autopairs disabled";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_TOGGLE_AUTO_LIST -> {
                ui.autoListSetting = !ui.autoListSetting;
                statusMessage = ui.autoListSetting
                    ? "Auto list enabled"
                    : "Auto list disabled";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_TOGGLE_WHITESPACE -> {
                var off = dev.tuink.tui.flow.WhitespaceMode.OFF;
                ui.whitespaceModeSetting = ui.whitespaceModeSetting == off
                    ? dev.tuink.tui.flow.WhitespaceMode.DETAILED : off;
                statusMessage = ui.whitespaceModeSetting != off
                    ? "Visible whitespace enabled"
                    : "Visible whitespace disabled";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_TOGGLE_SYNTAX -> {
                var availability = surface.availability(command);
                if (!availability.enabled()) return DispatchResult.handled(availability.reason(), StatusLevel.WARNING);
                ui.syntaxHighlightingSetting = !ui.syntaxHighlightingSetting;
                statusMessage = ui.syntaxHighlightingSetting
                    ? "Syntax highlighting enabled"
                    : "Syntax highlighting disabled";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_TOGGLE_RAINBOW_BRACKETS -> {
                var availability = surface.availability(command);
                if (!availability.enabled()) return DispatchResult.handled(availability.reason(), StatusLevel.WARNING);
                ui.rainbowBracketsSetting = !ui.rainbowBracketsSetting;
                statusMessage = ui.rainbowBracketsSetting
                    ? "Rainbow brackets enabled"
                    : "Rainbow brackets disabled";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_TOGGLE_SELECTION_HIGHLIGHT -> {
                ui.toggleTextOption(dev.tuink.tui.flow.TextViewPreferences.View.EDITOR, dev.tuink.tui.flow.TextViewPreferences.Feature.SELECTION_MATCHES);
                statusMessage = ui.autoSelectionHighlightSetting
                    ? "Auto highlight selection enabled"
                    : "Auto highlight selection disabled";
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_CYCLE_GUTTER_DIFF -> {
                ui.gutterDiffModeSetting = nextGutterDiffMode(ui.gutterDiffModeSetting);
                statusMessage = "Gutter diff: " + ui.gutterDiffModeSetting.label();
                return DispatchResult.handled(statusMessage);
            }
            case VIEW_CYCLE_TAB_WIDTH -> {
                ui.tabWidthSetting = ui.tabWidthSetting <= 2 ? 4 : 2;
                statusMessage = ui.tabWidthSetting <= 2
                    ? "Thin tabs enabled (2)"
                    : "Thin tabs disabled (4)";
                return DispatchResult.handled(statusMessage);
            }
            case SETTINGS_CYCLE_TAB_INSERT_MODE -> {
                ui.tabInsertModeSetting = nextTabInsertMode(ui.tabInsertModeSetting);
                statusMessage = "Tab insert mode: " + ui.tabInsertModeSetting.label();
                return DispatchResult.handled(statusMessage);
            }
            case HELP_KEY_HINTS -> {
                return DispatchResult.requested(Intent.HELP_HINTS);
            }
            case HELP_LICENSES -> {
                return DispatchResult.requested(Intent.HELP_LICENSES);
            }
            case HELP_AUTHOR -> {
                return DispatchResult.requested(Intent.HELP_AUTHOR);
            }
            default -> {
                return DispatchResult.notHandled();
            }
        }
    }

    private static DispatchResult execute(TuinkCommand command, UiSessionState ui, DispatchContext ctx) {
        if (ui.readingModeSetting && command.editsDocumentText()) {
            return DispatchResult.handled("Reading mode: editing is disabled");
        }
        String statusMessage = null;
        switch (command) {
            case SEARCH_OPEN -> {
                return DispatchResult.requested(Intent.FIND);
            }
            case EDIT_COPY -> {
                try {
                    if (ctx.engine().hasSelection()) {
                        statusMessage = ctx.execute(DocumentCommand.EditAction.COPY).performed() ? "Copied selection" : "Nothing to copy";
                    } else {
                        statusMessage = ctx.execute(DocumentCommand.EditAction.COPY).performed() ? "Copied line" : "Nothing to copy";
                    }
                } catch (ClipboardLimitException limit) {
                    return DispatchResult.handled(limit.getMessage(), StatusLevel.ERROR);
                }
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_CUT -> {
                try {
                    if (ctx.engine().hasSelection()) {
                        statusMessage = ctx.execute(DocumentCommand.EditAction.CUT).performed() ? "Cut selection" : "Nothing to cut";
                    } else {
                        statusMessage = ctx.execute(DocumentCommand.EditAction.CUT).performed() ? "Cut line" : "Nothing to cut";
                    }
                } catch (ClipboardLimitException limit) {
                    return DispatchResult.handled(limit.getMessage(), StatusLevel.ERROR);
                }
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_PASTE -> {
                try {
                    statusMessage = ctx.execute(DocumentCommand.EditAction.PASTE).performed() ? "Pasted" : "Clipboard empty";
                } catch (DocumentEditLimitException limit) {
                    return DispatchResult.handled(limit.getMessage(), StatusLevel.ERROR);
                }
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_UNDO -> {
                DocumentFileMetadata before = ctx.engine().model().fileMetadata();
                statusMessage = ctx.execute(DocumentCommand.EditAction.UNDO).performed()
                    ? historyMessage("Undo", before, ctx.engine().model().fileMetadata()) : "Nothing to undo";
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_REDO -> {
                DocumentFileMetadata before = ctx.engine().model().fileMetadata();
                statusMessage = ctx.execute(DocumentCommand.EditAction.REDO).performed()
                    ? historyMessage("Redo", before, ctx.engine().model().fileMetadata()) : "Nothing to redo";
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_SELECT_ALL -> {
                statusMessage = ctx.execute(DocumentCommand.EditAction.SELECT_ALL).performed() ? "Selected all" : "Nothing to select";
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_TOGGLE_LINE_COMMENT -> {
                DocumentCommandResult.Applied result;
                try {
                    result = ctx.execute(DocumentCommand.EditAction.TOGGLE_LINE_COMMENT);
                } catch (DocumentEditLimitException limit) {
                    return DispatchResult.handled("Comment change is too large for available memory. Select fewer lines.",
                        StatusLevel.ERROR);
                }
                return switch (result.commentAction()) {
                    case COMMENTED -> DispatchResult.handled(
                        "Commented " + lineCountLabel(result.affectedCount())
                    );
                    case UNCOMMENTED -> DispatchResult.handled(
                        "Uncommented " + lineCountLabel(result.affectedCount())
                    );
                    case UNSUPPORTED -> DispatchResult.handled(
                        "Line comments are not supported for this file type",
                        StatusLevel.WARNING
                    );
                    case NONE -> throw new IllegalStateException("Comment command returned no action");
                    case NO_CONTENT -> DispatchResult.handled(
                        "No non-empty lines to comment",
                        StatusLevel.WARNING
                    );
                };
            }
            case EDIT_INSERT_TAB -> {
                ctx.execute(DocumentCommand.EditAction.INSERT_TAB);
                return DispatchResult.handled("");
            }
            case CURSOR_UP -> {
                ctx.navigation().moveUp(false, ctx.contentColumns(), ui.wrapLinesSetting, ui.wrapWordsSetting);
                return DispatchResult.followCursor();
            }
            case CURSOR_DOWN -> {
                ctx.navigation().moveDown(false, ctx.contentColumns(), ui.wrapLinesSetting, ui.wrapWordsSetting);
                return DispatchResult.followCursor();
            }
            case CURSOR_LEFT -> {
                ctx.navigate(DocumentCommand.Navigation.LEFT, false);
                return DispatchResult.followCursor();
            }
            case CURSOR_RIGHT -> {
                ctx.navigate(DocumentCommand.Navigation.RIGHT, false);
                return DispatchResult.followCursor();
            }
            case CURSOR_SELECT_UP -> {
                ctx.navigation().moveUp(true, ctx.contentColumns(), ui.wrapLinesSetting, ui.wrapWordsSetting);
                return DispatchResult.followCursor();
            }
            case CURSOR_SELECT_DOWN -> {
                ctx.navigation().moveDown(true, ctx.contentColumns(), ui.wrapLinesSetting, ui.wrapWordsSetting);
                return DispatchResult.followCursor();
            }
            case CURSOR_SELECT_LEFT -> {
                ctx.navigate(DocumentCommand.Navigation.LEFT, true);
                return DispatchResult.followCursor();
            }
            case CURSOR_SELECT_RIGHT -> {
                ctx.navigate(DocumentCommand.Navigation.RIGHT, true);
                return DispatchResult.followCursor();
            }
            case CURSOR_WORD_LEFT -> {
                ctx.navigate(DocumentCommand.Navigation.WORD_LEFT, false);
                return DispatchResult.followCursor();
            }
            case CURSOR_WORD_RIGHT -> {
                ctx.navigate(DocumentCommand.Navigation.WORD_RIGHT, false);
                return DispatchResult.followCursor();
            }
            case CURSOR_PAGE_UP -> {
                ctx.navigation().pageUp(ctx.contentRows(), ctx.contentColumns(), ui.wrapLinesSetting, ui.wrapWordsSetting);
                return DispatchResult.handled(null).withViewportPolicy(ctx.engine().hasSelection()
                    ? CursorPolicy.PAGE_SCROLL : CursorPolicy.FOLLOW_CURSOR);
            }
            case CURSOR_PAGE_DOWN -> {
                ctx.navigation().pageDown(ctx.contentRows(), ctx.contentColumns(), ui.wrapLinesSetting, ui.wrapWordsSetting);
                return DispatchResult.handled(null).withViewportPolicy(ctx.engine().hasSelection()
                    ? CursorPolicy.PAGE_SCROLL : CursorPolicy.FOLLOW_CURSOR);
            }
            case CURSOR_HOME, CURSOR_SELECT_HOME -> {
                boolean selecting = command == TuinkCommand.CURSOR_SELECT_HOME;
                if (ui.smartHomeEndSetting) {
                    ctx.navigate(DocumentCommand.Navigation.HOME_SMART, selecting);
                } else {
                    ctx.navigate(DocumentCommand.Navigation.HOME, selecting);
                }
                return DispatchResult.followCursor();
            }
            case CURSOR_END, CURSOR_SELECT_END -> {
                boolean selecting = command == TuinkCommand.CURSOR_SELECT_END;
                if (ui.smartHomeEndSetting) {
                    ctx.navigate(DocumentCommand.Navigation.END_SMART, selecting);
                } else {
                    ctx.navigate(DocumentCommand.Navigation.END, selecting);
                }
                return DispatchResult.followCursor();
            }
            case CURSOR_DOCUMENT_START, CURSOR_SELECT_DOCUMENT_START -> {
                ctx.navigate(DocumentCommand.Navigation.DOCUMENT_START, command == TuinkCommand.CURSOR_SELECT_DOCUMENT_START);
                return DispatchResult.followCursor();
            }
            case CURSOR_DOCUMENT_END, CURSOR_SELECT_DOCUMENT_END -> {
                ctx.navigate(DocumentCommand.Navigation.DOCUMENT_END, command == TuinkCommand.CURSOR_SELECT_DOCUMENT_END);
                return DispatchResult.followCursor();
            }
            case EDIT_BACKSPACE -> {
                ctx.execute(DocumentCommand.EditAction.BACKSPACE);
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_DELETE_FORWARD -> {
                ctx.execute(DocumentCommand.EditAction.DELETE_FORWARD);
                return DispatchResult.handled(statusMessage);
            }
            case EDIT_INSERT_NEWLINE -> {
                ctx.execute(DocumentCommand.EditAction.NEWLINE);
                return DispatchResult.handled(statusMessage);
            }
            case UI_ESCAPE, SEARCH_REPLACE -> {
                return DispatchResult.handled(null);
            }
            default -> {
                return DispatchResult.notHandled();
            }
        }
    }

    private static TabInsertMode nextTabInsertMode(TabInsertMode mode) {
        return mode == null ? TabInsertMode.AUTO : mode.next();
    }

    private static String historyMessage(String action, DocumentFileMetadata before, DocumentFileMetadata after) {
        return before.charset().equals(after.charset()) && before.bomKind() == after.bomKind()
            ? action : action + ": encoding restored to " + after.charset().displayName()
                + (after.bomKind() == dev.tuink.editor.storage.BomKind.NONE ? " without BOM" : " with BOM");
    }

    private static GutterDiffMode nextGutterDiffMode(GutterDiffMode mode) {
        return mode == null ? GutterDiffMode.MYERS : mode.next();
    }

    private static String lineCountLabel(int count) {
        return count + (count == 1 ? " line" : " lines");
    }

    record DispatchContext(
        EditorEngine engine,
        int contentRows,
        int contentColumns,
        EditorViewNavigation navigation,
        TuiDocumentSession documentSession
    ) {
        DispatchContext {
            if (engine == null ? navigation != null || documentSession != null
                : navigation == null || navigation.engine() != engine
                    || documentSession == null || documentSession.view().engine() != engine) {
                throw new IllegalArgumentException("navigation and commands must belong to the context's editor view");
            }
        }

        DocumentCommandResult.Applied execute(DocumentCommand.EditAction action) {
            return documentSession.execute(new DocumentCommand.Edit(action));
        }

        void navigate(DocumentCommand.Navigation action, boolean selecting) {
            documentSession.execute(new DocumentCommand.Navigate(action, selecting));
        }
    }

    enum StatusLevel {
        INFO,
        WARNING,
        ERROR
    }

    enum Intent { NONE, FIND, HELP_HINTS, HELP_LICENSES, HELP_AUTHOR }

    /** Result of the selected recipient; viewport policy follows executed effects. */
    record DispatchResult(boolean handled, String statusMessage, StatusLevel statusLevel, CursorPolicy viewportPolicy, Intent intent) {
        static DispatchResult requested(Intent intent) {
            return new DispatchResult(true, null, StatusLevel.INFO, CursorPolicy.PRESERVE, intent);
        }
        static DispatchResult handled(String statusMessage) {
            return handled(statusMessage, StatusLevel.INFO);
        }

        static DispatchResult handled(String statusMessage, StatusLevel statusLevel) {
            return new DispatchResult(true, statusMessage, statusLevel, CursorPolicy.PRESERVE, Intent.NONE);
        }

        static DispatchResult followCursor() {
            return handled(null).withViewportPolicy(CursorPolicy.FOLLOW_CURSOR);
        }

        DispatchResult withViewportPolicy(CursorPolicy policy) {
            return new DispatchResult(handled, statusMessage, statusLevel, Objects.requireNonNull(policy), intent);
        }

        static DispatchResult notHandled() {
            return new DispatchResult(false, null, StatusLevel.INFO, CursorPolicy.PRESERVE, Intent.NONE);
        }
    }

    private record DocumentInteraction(long revision, Position cursor, Position selection) {
        static DocumentInteraction capture(EditorEngine engine) {
            return engine == null ? new DocumentInteraction(-1, null, null)
                : new DocumentInteraction(engine.model().revision(), engine.state().getCursor(),
                    engine.state().getSelectionAnchor());
        }

        boolean changed(EditorEngine engine) {
            return engine != null && (revision != engine.model().revision()
                || !Objects.equals(cursor, engine.state().getCursor())
                || !Objects.equals(selection, engine.state().getSelectionAnchor()));
        }
    }
}
