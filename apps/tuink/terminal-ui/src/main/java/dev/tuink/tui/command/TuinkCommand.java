package dev.tuink.tui.command;

import dev.tuink.editor.command.CommandId;
import java.util.Objects;
import java.util.Optional;

/** Built-in semantic editor commands, independent of their keyboard or menu bindings. */
public enum TuinkCommand {
    APP_QUIT("tuink.app.quit", "Quit"),
    DIALOG_CONFIRM_SAVE("tuink.dialog.confirm-save", "Save confirmation"),
    DIALOG_CONFIRM_DISCARD("tuink.dialog.confirm-discard", "Discard confirmation"),
    DIALOG_CONFIRM_CANCEL("tuink.dialog.confirm-cancel", "Cancel confirmation"),

    DOCUMENT_RECOVER_DRAFTS("tuink.document.recover-drafts", "Recover drafts"),
    DOCUMENT_OPEN("tuink.document.open", "Open document"),
    DOCUMENT_SAVE("tuink.document.save", "Save document"),
    DOCUMENT_RESTORE_DELETED("tuink.document.restore-deleted", "Restore deleted file"),
    DOCUMENT_SAVE_AS("tuink.document.save-as", "Save document as"),
    DOCUMENT_UPDATE_EXTERNAL("tuink.document.update-external", "Update from disk"),
    DOCUMENT_FORMAT("tuink.document.format", "Change document format"),
    DOCUMENT_FORMAT_APPLY("tuink.document.format.apply", "Apply document format"),
    DOCUMENT_FORMAT_CANCEL("tuink.document.format.cancel", "Cancel document format"),
    DOCUMENT_OPEN_ENCODING("tuink.document.open-encoding", "Open with encoding"),
    DOCUMENT_REOPEN_ENCODING("tuink.document.reopen-encoding", "Reopen with encoding"),

    EDIT_UNDO("tuink.edit.undo", "Undo"),
    EDIT_REDO("tuink.edit.redo", "Redo"),
    EDIT_CUT("tuink.edit.cut", "Cut"),
    EDIT_COPY("tuink.edit.copy", "Copy"),
    EDIT_PASTE("tuink.edit.paste", "Paste"),
    EDIT_SELECT_ALL("tuink.edit.select-all", "Select all"),
    EDIT_TOGGLE_LINE_COMMENT("tuink.edit.toggle-line-comment", "Toggle line comment"),
    EDIT_INSERT_TAB("tuink.edit.insert-tab", "Insert tab"),
    EDIT_INSERT_NEWLINE("tuink.edit.insert-newline", "Insert newline"),
    EDIT_BACKSPACE("tuink.edit.backspace", "Backspace"),
    EDIT_DELETE_FORWARD("tuink.edit.delete-forward", "Delete forward"),

    CURSOR_UP("tuink.cursor.up", "Move cursor up"),
    CURSOR_DOWN("tuink.cursor.down", "Move cursor down"),
    CURSOR_LEFT("tuink.cursor.left", "Move cursor left"),
    CURSOR_RIGHT("tuink.cursor.right", "Move cursor right"),
    CURSOR_SELECT_UP("tuink.cursor.select-up", "Select up"),
    CURSOR_SELECT_DOWN("tuink.cursor.select-down", "Select down"),
    CURSOR_SELECT_LEFT("tuink.cursor.select-left", "Select left"),
    CURSOR_SELECT_RIGHT("tuink.cursor.select-right", "Select right"),
    CURSOR_WORD_LEFT("tuink.cursor.word-left", "Move one word left"),
    CURSOR_WORD_RIGHT("tuink.cursor.word-right", "Move one word right"),
    CURSOR_PAGE_UP("tuink.cursor.page-up", "Page up"),
    CURSOR_PAGE_DOWN("tuink.cursor.page-down", "Page down"),
    CURSOR_HOME("tuink.cursor.home", "Move to line start"),
    CURSOR_END("tuink.cursor.end", "Move to line end"),
    CURSOR_SELECT_HOME("tuink.cursor.select-home", "Select to line start"),
    CURSOR_SELECT_END("tuink.cursor.select-end", "Select to line end"),
    CURSOR_DOCUMENT_START("tuink.cursor.document-start", "Move to document start"),
    CURSOR_DOCUMENT_END("tuink.cursor.document-end", "Move to document end"),
    CURSOR_SELECT_DOCUMENT_START("tuink.cursor.select-document-start", "Select to document start"),
    CURSOR_SELECT_DOCUMENT_END("tuink.cursor.select-document-end", "Select to document end"),

    SEARCH_OPEN("tuink.search.open", "Open search"),
    PROJECT_SEARCH_OPEN("tuink.project-search.open", "Search in working folder"),
    PROJECT_SEARCH_IN_FOLDER("tuink.project-search.folder", "Search in selected folder"),
    PROJECT_SEARCH_SETTINGS("tuink.project-search.settings", "Project search settings"),
    SETTINGS_GIT_REFRESH("tuink.settings.git.refresh", "Git background refresh interval"),
    SETTINGS_GIT_ENTRIES("tuink.settings.git.entries", "Git status and file list limit"),
    SETTINGS_GIT_HISTORY("tuink.settings.git.history", "Git history limit"),
    SETTINGS_GIT_DIFF("tuink.settings.git.diff", "Git Diff input size limit"),
    SETTINGS_GIT_LOG("tuink.settings.git.log", "Git operation output retention"),
    SETTINGS_GIT_CAPABILITIES("tuink.settings.git.capabilities", "Inspect Git capabilities"),
    GIT_OPEN("tuink.git.open", "Show Git changes"),
    GIT_OPEN_ROOT("tuink.git.open-root", "Open repository in Files"),
    GIT_REFRESH("tuink.git.refresh", "Refresh Git status"),
    GIT_SELECTION_OPEN("tuink.git.selection.open", "Open selected Git changes"),
    GIT_SELECTION_MERGE_BASE("tuink.git.selection.merge-base", "Compare selected branch from merge base"),
    GIT_STAGE_FILE("tuink.git.selection.stage", "Stage selected file"),
    GIT_UNSTAGE("tuink.git.selection.unstage", "Unstage selected file"),
    GIT_STAGE_ALL("tuink.git.stage-all", "Stage all saved changes"),
    GIT_UNSTAGE_ALL("tuink.git.unstage-all", "Unstage all"),
    GIT_COMMIT("tuink.git.commit", "Commit staged changes"),
    GIT_REMOTES("tuink.git.remotes", "Open remotes"),
    GIT_REMOTE_ADD("tuink.git.remote-add", "Add remote"),
    GIT_REMOTE_EDIT("tuink.git.remote-edit", "Edit selected remote"),
    GIT_REMOTE_REMOVE("tuink.git.remote-remove", "Remove local remote configuration"),
    GIT_FETCH("tuink.git.fetch", "Fetch"),
    GIT_FETCH_ALL("tuink.git.fetch-all", "Fetch all"),
    GIT_PUSH("tuink.git.push", "Push"),
    GIT_PUSH_TAGS("tuink.git.push-tags", "Push tags"),
    GIT_DELETE_REMOTE_BRANCH("tuink.git.delete-remote-branch", "Delete remote branch"),
    GIT_DELETE_REMOTE_TAG("tuink.git.delete-remote-tag", "Delete remote tag"),
    GIT_PULL_FF("tuink.git.pull-ff", "Pull Fast-forward only"),
    GIT_CLONE("tuink.git.clone", "Clone repository"),
    GIT_INIT("tuink.git.init", "Create repository"),
    GIT_AMEND("tuink.git.amend", "Amend HEAD"),
    GIT_COMPARE_COMMITS("tuink.git.compare-commits", "Compare commit trees"),
    GIT_HISTORY_FILTERS("tuink.git.history-filters", "History filters"),
    GIT_CLEAR_HISTORY_FILTERS("tuink.git.clear-history-filters", "Clear history filters"),
    GIT_BLAME_TOGGLE("tuink.git.blame", "Toggle Blame column"),
    GIT_BLAME_DETAILS("tuink.git.blame-details", "Show line commit"),
    GIT_BLAME_PREVIOUS("tuink.git.blame-previous", "Open previous revision"),
    GIT_REF_ACTION("tuink.git.ref.action", "Local branch or tag action"),
    GIT_CONTENT_ACTION("tuink.git.content.action", "Selected Git text or file version action"),
    SETTINGS_GIT_IDENTITY("tuink.settings.git.identity", "Git identity"),
    GIT_STAGE_SAVED("tuink.git.selection.stage-saved", "Stage selected saved file version"),
    GIT_OPERATION_DETAILS("tuink.git.operation.details", "Show Git operation details"),
    GIT_OPERATION_STOP("tuink.git.operation.stop", "Stop current Git operation"),
    GIT_OPERATION_CHECK("tuink.git.operation.check", "Check actual Git operation result"),
    NOTES_OPEN_FOLDER("tuink.notes.open-folder", "Open notes folder"),
    NOTES_USE_CURRENT_FOLDER("tuink.notes.use-current-folder", "Use current folder for notes"),
    NOTES_EXIT_MODE("tuink.notes.exit-mode", "Exit notes mode"),
    NOTES_CREATE("tuink.notes.create", "Create note"),
    NOTES_PROPERTIES("tuink.notes.properties", "Note properties"),
    NOTES_TOGGLE_FAVORITE("tuink.notes.toggle-favorite", "Toggle favorite note"),
    NOTES_TRASH("tuink.notes.trash", "Move note to Trash"),
    NOTES_RESTORE("tuink.notes.restore", "Restore note"),
    NOTES_DELETE_PERMANENTLY("tuink.notes.delete-permanently", "Delete note permanently"),
    NOTES_ATTACHMENTS("tuink.notes.attachments", "Note attachments"),
    NOTES_SEARCH("tuink.notes.search", "Find in notes"),
    NOTES_OVERVIEW("tuink.notes.overview", "Focus notes overview"),
    NOTES_REFRESH("tuink.notes.refresh", "Refresh notes"),
    NOTES_FOLDER_SETTINGS("tuink.notes.folder-settings", "Notes folder settings"),
    NOTES_TOGGLE_AUTOMATIC("tuink.notes.toggle-automatic", "Open this folder in Notes automatically"),
    NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS("tuink.notes.toggle-markdown-open-both-tabs", "Toggle opening both Markdown tabs for notes"),
    NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW("tuink.notes.toggle-markdown-open-in-preview", "Toggle opening notes in Markdown Preview"),
    NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE("tuink.notes.toggle-markdown-replace-tab-on-toggle", "Toggle replacing the Notes Markdown tab on Ctrl+P"),
    NOTES_SORT_TITLE("tuink.notes.sort-title", "Sort notes by title"),
    NOTES_SORT_CREATED("tuink.notes.sort-created", "Sort notes by creation date"),
    NOTES_SORT_MODIFIED("tuink.notes.sort-modified", "Sort notes by modification date"),
    NOTES_SORT_REVERSE("tuink.notes.sort-reverse", "Reverse notes order"),
    NOTES_TOGGLE_DATES("tuink.notes.toggle-dates", "Toggle note dates"),
    VIEW_REVEAL_SOURCE("tuink.view.reveal-source", "Open source"),
    GIT_BRANCHES("tuink.git.branches", "Git branches"),
    GIT_HISTORY("tuink.git.history", "Git history"),
    FILE_HISTORY("tuink.file.history", "File history"),
    SEARCH_NEXT("tuink.search.next", "Find next"),
    SEARCH_PREVIOUS("tuink.search.previous", "Previous match"),
    SEARCH_REPLACE("tuink.search.replace", "Replace"),
    SEARCH_REPLACE_ALL("tuink.search.replace-all", "Replace all"),
    SEARCH_CLOSE("tuink.search.close", "Close search"),
    SEARCH_FOCUS_NEXT("tuink.search.focus-next", "Move search focus"),
    SEARCH_NAVIGATE_LEFT("tuink.search.navigate-left", "Navigate search left"),
    SEARCH_NAVIGATE_RIGHT("tuink.search.navigate-right", "Navigate search right"),
    SEARCH_NAVIGATE_UP("tuink.search.navigate-up", "Navigate search up"),
    SEARCH_NAVIGATE_DOWN("tuink.search.navigate-down", "Navigate search down"),
    SEARCH_FIELD_BACKSPACE("tuink.search.field-backspace", "Delete search text backward"),
    SEARCH_FIELD_DELETE("tuink.search.field-delete", "Delete search text forward"),
    SEARCH_FIELD_HOME("tuink.search.field-home", "Move to start of search field"),
    SEARCH_FIELD_END("tuink.search.field-end", "Move to end of search field"),

    TAB_NEW("tuink.tab.new", "New tab"),
    TAB_CLOSE("tuink.tab.close", "Close tab"),
    TAB_NEXT("tuink.tab.next", "Next tab"),
    TAB_PREVIOUS("tuink.tab.previous", "Previous tab"),
    TAB_ACTIVATE("tuink.tab.activate", "Activate tab"),
    DOCUMENT_DISMISS_DELETED_NOTICE("tuink.document.dismiss-deleted-notice", "Dismiss deleted file warning"),

    MENU_FILE("tuink.menu.file", "Open File menu"),
    MENU_EDIT("tuink.menu.edit", "Open Edit menu"),
    MENU_VIEW("tuink.menu.view", "Open View menu"),
    MENU_TABS("tuink.menu.tabs", "Open Tab menu"),
    MENU_SETTINGS("tuink.menu.settings", "Open Settings menu"),
    MENU_HELP("tuink.menu.help", "Open Help menu"),
    MENU_EXPLORER("tuink.menu.explorer", "Open Explorer menu"),
    MENU_NOTES("tuink.menu.notes", "Open Notes menu"),
    MENU_GIT("tuink.menu.git", "Open Git menu"),

    VIEW_TOGGLE_TAB_BAR("tuink.view.toggle-tab-bar", "Toggle tab bar"),
    VIEW_TOGGLE_DOCUMENT_PATH("tuink.view.toggle-document-path", "Toggle document path"),
    VIEW_TOGGLE_MARKDOWN_PREVIEW("tuink.view.toggle-markdown-preview", "Toggle Markdown preview"),
    VIEW_TOGGLE_LOG("tuink.view.toggle-log", "Toggle Log mode for this tab"),
    VIEW_PREVIEW_COPY_SOURCE("tuink.view.preview.copy-source", "Copy block source"),
    VIEW_PREVIEW_COPY_TABLE_TSV("tuink.view.preview.copy-table-tsv", "Copy table as TSV"),
    VIEW_PREVIEW_FOLLOW_LINK("tuink.view.preview.follow-link", "Follow internal link"),
    VIEW_PREVIEW_NEXT_HEADING("tuink.view.preview.next-heading", "Next heading"),
    VIEW_PREVIEW_PREVIOUS_HEADING("tuink.view.preview.previous-heading", "Previous heading"),
    VIEW_TOGGLE_LINE_WRAP("tuink.view.toggle-line-wrap", "Toggle line wrapping"),
    VIEW_TOGGLE_WORD_WRAP("tuink.view.toggle-word-wrap", "Toggle word wrapping"),
    VIEW_TEXT_OPTIONS("tuink.view.text-options", "Text display options"),
    VIEW_TEXT_TOGGLE("tuink.view.text-toggle", "Toggle text display option"),
    VIEW_TEXT_BACK("tuink.view.text-back", "Back to View"),
    VIEW_TOGGLE_ACTIVE_GUTTER("tuink.view.toggle-active-gutter", "Toggle active gutter highlight"),
    VIEW_TOGGLE_WHITESPACE("tuink.view.toggle-whitespace", "Toggle visible whitespace"),
    VIEW_TOGGLE_SYNTAX("tuink.view.toggle-syntax", "Toggle syntax highlighting"),
    VIEW_TOGGLE_RAINBOW_BRACKETS("tuink.view.toggle-rainbow-brackets", "Toggle rainbow brackets"),
    VIEW_TOGGLE_SELECTION_HIGHLIGHT("tuink.view.toggle-selection-highlight", "Toggle selection highlight"),
    VIEW_CYCLE_GUTTER_DIFF("tuink.view.cycle-gutter-diff", "Cycle gutter diff"),
    VIEW_CYCLE_TAB_WIDTH("tuink.view.cycle-tab-width", "Cycle tab width"),
    VIEW_DIFF_UNIFIED("tuink.view.diff-unified", "Unified Diff"),
    VIEW_DIFF_PARALLEL("tuink.view.diff-parallel", "Parallel Diff"),
    VIEW_PALETTES_SINGLE("tuink.view.palettes-single", "Single palette layout"),
    VIEW_PALETTES_EQUAL("tuink.view.palettes-equal", "Equal palette layout"),
    VIEW_PALETTES_CUSTOM("tuink.view.palettes-custom", "Custom palette layout"),
    VIEW_CYCLE_THEME("tuink.view.cycle-theme", "Cycle theme"),

    SETTINGS_TOGGLE_LOCAL_HISTORY("tuink.settings.toggle-local-history", "Toggle session local history"),
    SETTINGS_TOGGLE_READING_MODE("tuink.settings.toggle-reading-mode", "Toggle reading mode"),
    SETTINGS_TOGGLE_AUTO_RELOAD_UNMODIFIED("tuink.settings.toggle-auto-reload-unmodified", "Toggle automatic reload of unmodified files"),
    SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER("tuink.settings.toggle-auto-refresh-explorer", "Toggle automatic explorer refresh"),
    SETTINGS_TOGGLE_DRAG_SELECTED_TEXT("tuink.settings.toggle-drag-selected-text", "Toggle moving selected text with the mouse"),
    SETTINGS_TOGGLE_MOUSE("tuink.settings.toggle-mouse", "Toggle mouse input"),
    SETTINGS_TOGGLE_RIGHT_CLICK_CLIPBOARD("tuink.settings.toggle-right-click-clipboard", "Toggle right-click copy and paste"),
    SETTINGS_TOGGLE_CONFIRM_ON_CLOSE("tuink.settings.toggle-confirm-on-close", "Toggle close confirmation"),
    SETTINGS_TOGGLE_SMART_HOME_END("tuink.settings.toggle-smart-home-end", "Toggle smart Home and End"),
    SETTINGS_TOGGLE_AUTO_INDENT("tuink.settings.toggle-auto-indent", "Toggle auto indent"),
    SETTINGS_TOGGLE_AUTO_PAIRS("tuink.settings.toggle-auto-pairs", "Toggle auto pairs"),
    SETTINGS_TOGGLE_AUTO_LIST("tuink.settings.toggle-auto-list", "Toggle auto list"),
    SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS("tuink.settings.toggle-markdown-open-both-tabs", "Toggle opening both Markdown tabs"),
    SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW("tuink.settings.toggle-markdown-open-in-preview", "Toggle opening Markdown in Preview"),
    SETTINGS_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE("tuink.settings.toggle-markdown-replace-tab-on-toggle", "Toggle replacing the Markdown tab on Ctrl+P"),
    SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX("tuink.settings.toggle-markdown-code-syntax", "Toggle Markdown Source code syntax highlighting"),
    SETTINGS_TOGGLE_MARKDOWN_VISUAL_COPY("tuink.settings.toggle-markdown-visual-copy", "Toggle copying Markdown Preview as displayed"),
    SETTINGS_TOGGLE_FILE_HISTORY_NOTIFICATIONS("tuink.settings.toggle-file-history-notifications", "Toggle file Undo/Redo notifications"),
    SETTINGS_CYCLE_TAB_INSERT_MODE("tuink.settings.cycle-tab-insert-mode", "Cycle tab insert mode"),
    SETTINGS_RESOURCE_MODE("tuink.settings.resource-mode", "Choose resource mode for new opens"),
    SETTINGS_RESOURCE_AUTO("tuink.settings.resource-auto", "Use automatic resource mode for new opens"),
    SETTINGS_RESOURCE_MEMORY("tuink.settings.resource-memory", "Save memory for new opens"),
    SETTINGS_RESOURCE_TIME("tuink.settings.resource-time", "Save time for new opens"),
    SETTINGS_LOG_MODE("tuink.settings.log-mode", "Choose Log mode preferences"),
    SETTINGS_LOG_AUTO_THRESHOLD("tuink.settings.log-auto-threshold", "Choose automatic Log mode threshold"),
    SETTINGS_LOG_AUTO_DISABLED("tuink.settings.log-auto-disabled", "Disable automatic Log mode"),
    SETTINGS_LOG_AUTO_100_MIB("tuink.settings.log-auto-100-mib", "Automatically use Log mode above 100 MiB"),
    SETTINGS_LOG_AUTO_250_MIB("tuink.settings.log-auto-250-mib", "Automatically use Log mode above 250 MiB"),
    SETTINGS_LOG_AUTO_500_MIB("tuink.settings.log-auto-500-mib", "Automatically use Log mode above 500 MiB"),
    SETTINGS_LOG_AUTO_1000_MIB("tuink.settings.log-auto-1000-mib", "Automatically use Log mode above 1000 MiB"),
    SETTINGS_LOG_REFRESH_INTERVAL("tuink.settings.log-refresh-interval", "Choose Log mode refresh interval"),
    SETTINGS_LOG_REFRESH_100_MS("tuink.settings.log-refresh-100-ms", "Refresh Log mode every 100 ms"),
    SETTINGS_LOG_REFRESH_250_MS("tuink.settings.log-refresh-250-ms", "Refresh Log mode every 250 ms"),
    SETTINGS_LOG_REFRESH_500_MS("tuink.settings.log-refresh-500-ms", "Refresh Log mode every 500 ms"),
    SETTINGS_LOG_REFRESH_1000_MS("tuink.settings.log-refresh-1000-ms", "Refresh Log mode every 1000 ms"),
    SETTINGS_LOG_REFRESH_2000_MS("tuink.settings.log-refresh-2000-ms", "Refresh Log mode every 2000 ms"),

    FOLDER_OPEN("tuink.folder.open", "Open folder"),
    FOLDER_CLOSE("tuink.folder.close", "Close folder"),
    EXPLORER_TOGGLE("tuink.explorer.toggle", "Toggle sidebar"),
    EXPLORER_FOCUS("tuink.explorer.focus", "Focus folders"),
    EXPLORER_REFRESH("tuink.explorer.refresh", "Refresh explorer"),
    EXPLORER_TOGGLE_HIDDEN("tuink.explorer.toggle-hidden", "Toggle hidden files and folders in explorer"),
    EXPLORER_TOGGLE_COMPACT_SIZES("tuink.explorer.toggle-compact-sizes", "Toggle compact file sizes in explorer"),
    EXPLORER_OPEN_DELETED("tuink.explorer.open-deleted", "Open deleted file version"),
    EXPLORER_DIFF_DELETED("tuink.explorer.diff-deleted", "Show file deletion Diff"),
    EXPLORER_RESTORE_DELETED("tuink.explorer.restore-deleted", "Restore deleted file"),
    EXPLORER_NEW_FILE("tuink.explorer.new-file", "Create file"),
    EXPLORER_NEW_DIRECTORY("tuink.explorer.new-directory", "Create directory"),
    EXPLORER_RENAME("tuink.explorer.rename", "Rename selected file or directory"),
    EXPLORER_COPY("tuink.explorer.copy", "Copy selected file or directory"),
    EXPLORER_MOVE("tuink.explorer.move", "Move selected file or directory"),
    EXPLORER_DELETE("tuink.explorer.delete", "Delete selected file or directory"),
    EXPLORER_TRASH("tuink.explorer.trash", "Move selected file or directory to Trash"),
    EXPLORER_UNDO("tuink.explorer.undo", "Undo file operation"),
    EXPLORER_REDO("tuink.explorer.redo", "Redo file operation"),
    EXPLORER_CYCLE_WIDTH("tuink.explorer.cycle-width", "Cycle explorer width"),
    FILE_BROWSER_TOGGLE_HIDDEN("tuink.file-browser.toggle-hidden", "Toggle hidden files"),

    HELP_KEY_HINTS("tuink.help.key-hints", "Show key hints"),
    HELP_LICENSES("tuink.help.licenses", "Show licenses"),
    HELP_AUTHOR("tuink.help.author", "Show author"),

    UI_ESCAPE("tuink.ui.escape", "Escape");

    private final CommandId id;
    private final String title;

    TuinkCommand(String id, String title) {
        this.id = CommandId.of(id);
        this.title = title;
    }

    public CommandId id() {
        return id;
    }

    public String title() {
        return title;
    }

    /** These commands still cycle without arguments; menus can select an explicit value. */
    public boolean supportsValueArgument() {
        return switch (this) {
            case VIEW_CYCLE_THEME, VIEW_CYCLE_GUTTER_DIFF, VIEW_CYCLE_TAB_WIDTH,
                SETTINGS_CYCLE_TAB_INSERT_MODE, EXPLORER_CYCLE_WIDTH,
                SETTINGS_GIT_REFRESH, SETTINGS_GIT_ENTRIES, SETTINGS_GIT_HISTORY, SETTINGS_GIT_DIFF, SETTINGS_GIT_LOG -> true;
            default -> false;
        };
    }

    /** Whether this command requests a change to document text or its edit history. */
    public boolean editsDocumentText() {
        return switch (this) {
            case EDIT_UNDO, EDIT_REDO, EDIT_CUT, EDIT_PASTE, EDIT_TOGGLE_LINE_COMMENT,
                EDIT_INSERT_TAB, EDIT_INSERT_NEWLINE, EDIT_BACKSPACE, EDIT_DELETE_FORWARD,
                SEARCH_REPLACE, SEARCH_REPLACE_ALL -> true;
            default -> false;
        };
    }

    public static Optional<TuinkCommand> fromId(CommandId id) {
        Objects.requireNonNull(id, "id");
        for (TuinkCommand command : values()) {
            if (command.id.equals(id)) {
                return Optional.of(command);
            }
        }
        return Optional.empty();
    }
}
