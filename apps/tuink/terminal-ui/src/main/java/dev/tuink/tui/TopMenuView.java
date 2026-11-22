package dev.tuink.tui;

import dev.tuiframe.explorer.file.FileTreeModel;

import static dev.tuink.tui.command.TuinkCommand.APP_QUIT;
import static dev.tuink.tui.command.TuinkCommand.DOCUMENT_OPEN;
import static dev.tuink.tui.command.TuinkCommand.DOCUMENT_SAVE;
import static dev.tuink.tui.command.TuinkCommand.DOCUMENT_SAVE_AS;
import static dev.tuink.tui.command.TuinkCommand.EDIT_COPY;
import static dev.tuink.tui.command.TuinkCommand.EDIT_CUT;
import static dev.tuink.tui.command.TuinkCommand.EDIT_PASTE;
import static dev.tuink.tui.command.TuinkCommand.EDIT_REDO;
import static dev.tuink.tui.command.TuinkCommand.EDIT_SELECT_ALL;
import static dev.tuink.tui.command.TuinkCommand.EDIT_TOGGLE_LINE_COMMENT;
import static dev.tuink.tui.command.TuinkCommand.EDIT_UNDO;
import static dev.tuink.tui.command.TuinkCommand.HELP_AUTHOR;
import static dev.tuink.tui.command.TuinkCommand.HELP_KEY_HINTS;
import static dev.tuink.tui.command.TuinkCommand.HELP_LICENSES;
import static dev.tuink.tui.command.TuinkCommand.SEARCH_OPEN;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_CYCLE_TAB_INSERT_MODE;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_AUTO_INDENT;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_AUTO_LIST;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_AUTO_PAIRS;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_CONFIRM_ON_CLOSE;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_MOUSE;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_RIGHT_CLICK_CLIPBOARD;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_VISUAL_COPY;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_READING_MODE;
import static dev.tuink.tui.command.TuinkCommand.SETTINGS_TOGGLE_SMART_HOME_END;
import static dev.tuink.tui.command.TuinkCommand.TAB_CLOSE;
import static dev.tuink.tui.command.TuinkCommand.TAB_NEW;
import static dev.tuink.tui.command.TuinkCommand.TAB_NEXT;
import static dev.tuink.tui.command.TuinkCommand.TAB_PREVIOUS;
import static dev.tuink.tui.command.TuinkCommand.VIEW_CYCLE_GUTTER_DIFF;
import static dev.tuink.tui.command.TuinkCommand.VIEW_CYCLE_TAB_WIDTH;
import static dev.tuink.tui.command.TuinkCommand.VIEW_CYCLE_THEME;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_ACTIVE_GUTTER;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_LINE_WRAP;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_RAINBOW_BRACKETS;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_SELECTION_HIGHLIGHT;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_SYNTAX;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_TAB_BAR;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_DOCUMENT_PATH;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_WHITESPACE;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_WORD_WRAP;

import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.TabInsertMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.text.TerminalText;
import dev.tuiframe.widget.FocusContext;
import dev.tuiframe.widget.FocusSpace;
import dev.tuiframe.widget.FocusScope;
import dev.tuiframe.widget.FocusResetPolicy;
import dev.tuiframe.widget.InteractionResult;
import dev.tuiframe.widget.InteractionVisibility;
import dev.tuiframe.widget.MenuBar;
import dev.tuiframe.widget.PlacedPointerCapture;
import dev.tuiframe.widget.PointerCaptureCancellation;
import dev.tuiframe.widget.RoutedTarget;
import dev.tuiframe.widget.Theme;
import dev.tuiframe.widget.WidgetState;
import dev.tuink.tui.ui.TabBarView;
import dev.tuink.tui.ui.DocumentCaption;
import dev.tuiframe.explorer.ui.PathPresentation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** TUInk menu descriptors and exact-frame adapter over the generic menu bar. */
final class TopMenuView {
    private static final String SEPARATOR = "----------------";
    private static final String DEFAULT_THEME_LABEL = "Cyan";
    private static final String MENU_SUFFIX = " | ";
    private static final String READING_BADGE = " READ ";

    private final CommandRouter commandRouter;
    private final ActiveSurface surface;
    private final List<MenuBar.Menu<CommandInvocation>> menus;
    private final MenuBar<CommandInvocation> widget;

    private TopMenuView(
        UiSessionState ui,
        List<TabItem> tabs,
        int activeTabIndex,
        String themeLabel,
        CommandRouter commandRouter,
        MenuBar.State state,
        TopMenuController.SettingsPage settingsPage,
        dev.tuink.tui.flow.TextViewPreferences.Feature textOptionsPage,
        ActiveSurface surface
    ) {
        Objects.requireNonNull(ui, "ui");
        List<TabItem> tabSnapshot = List.copyOf(Objects.requireNonNull(tabs, "tabs"));
        if (tabSnapshot.isEmpty()) {
            if (activeTabIndex != -1) {
                throw new IllegalArgumentException("activeTabIndex must be -1 for an empty tab list");
            }
        } else if (activeTabIndex < 0 || activeTabIndex >= tabSnapshot.size()) {
            throw new IllegalArgumentException("activeTabIndex must identify a tab");
        }
        String normalizedTheme = themeLabel == null || themeLabel.isBlank()
            ? DEFAULT_THEME_LABEL
            : themeLabel;
        CommandRouter requiredRouter = Objects.requireNonNull(commandRouter, "commandRouter");
        this.commandRouter = requiredRouter;
        this.surface = Objects.requireNonNull(surface);
        MenuBar.State requiredState = Objects.requireNonNull(state, "state");
        int openMenuIndex = requiredState.isOpen() ? requiredState.openMenuIndex() : -1;
        this.menus = List.of(
            menu(" File ", 2, openMenuIndex == TopMenuController.FILE_INDEX ? fileEntries(ui, surface) : List.of()),
            menu(" Explorer ", 2, openMenuIndex == TopMenuController.EXPLORER_INDEX
                ? explorerEntries(ui, surface) : List.of()),
            menu(" Edit ", 1, openMenuIndex == TopMenuController.EDIT_INDEX ? editEntries(surface) : List.of()),
            menu(
                " View ",
                1,
                openMenuIndex == TopMenuController.VIEW_INDEX
                    ? viewEntries(ui, surface, normalizedTheme, textOptionsPage)
                    : List.of()
            ),
            menu(
                " Tab ",
                1,
                openMenuIndex == TopMenuController.TABS_INDEX
                    ? tabEntries(tabSnapshot, activeTabIndex, requiredRouter)
                    : List.of()
            ),
            menu(
                " Settings ",
                1,
                openMenuIndex == TopMenuController.SETTINGS_INDEX
                    ? settingsEntries(ui, surface, settingsPage) : List.of()
            ),
            menu(" Help ", 1, openMenuIndex == TopMenuController.HELP_INDEX ? helpEntries() : List.of()),
            menu(" Notes ", 1, openMenuIndex == TopMenuController.NOTES_INDEX ? notesEntries(ui, surface) : List.of()),
            new MenuBar.Menu<>(" Git ", 1, openMenuIndex == TopMenuController.GIT_INDEX
                ? prepareEntries(gitEntries(ui)) : List.of(), ui.gitAvailable || ui.gitFileHistoryAvailable)
        );
        this.widget = new MenuBar<>(menus, requiredState);
    }

    static TopMenuView build(UiSessionState ui, List<TabItem> tabs, int activeTabIndex,
        String themeLabel, CommandRouter commandRouter, MenuBar.State state, ActiveSurface surface) {
        return new TopMenuView(ui, tabs, activeTabIndex, themeLabel, commandRouter, state,
            TopMenuController.SettingsPage.MAIN, null, surface);
    }

    static TopMenuView buildForController(UiSessionState ui, List<TabItem> tabs, int activeTabIndex,
        String themeLabel, CommandRouter commandRouter, TopMenuController controller, ActiveSurface surface) {
        Objects.requireNonNull(controller, "controller");
        return new TopMenuView(ui, tabs, activeTabIndex, themeLabel, commandRouter,
            controller.state(), controller.settingsPage(), controller.textOptionsPage(), surface);
    }

    Placement place(Rect fullLayerBounds) {
        return place(fullLayerBounds, false);
    }

    Placement place(Rect fullLayerBounds, boolean readingMode) {
        return place(fullLayerBounds, readingMode, false);
    }

    Placement place(Rect fullLayerBounds, boolean readingMode, boolean dirty) {
        Rect bounds = Objects.requireNonNull(fullLayerBounds, "fullLayerBounds");
        int readWidth = readingMode ? Math.min(bounds.width(), CellText.width(READING_BADGE)) : 0;
        int bodyWidth = bounds.width() - readWidth;
        boolean compact = bodyWidth < menuPrefixWidth() + (dirty ? 2 : 0) + 1;
        int dirtyWidth = dirty && compact && bodyWidth > 0 ? 1 : 0;
        MenuBar.Placement<CommandInvocation> placed = widget.layout(
            bounds, readWidth + dirtyWidth
        );
        boolean enabled = InteractionVisibility.FULL_BOUNDS.allows(placed.bounds(), bounds);
        FocusContext context = new FocusContext(
            enabled && placed.state().isOpen(),
            enabled,
            FocusSpace.root(bounds)
        );
        return new Placement(placed, context, menus.stream().map(MenuBar.Menu::enabled).toList());
    }

    List<MenuBar.Menu<CommandInvocation>> menus() {
        return menus;
    }

    /** Builds the raster-owned remainder of row zero without retained side effects. */
    TopBar topBar(Path currentFile, boolean dirty, int cols, boolean readingMode) {
        String prefix = " ".repeat(widget.preferredBarWidth()) + MENU_SUFFIX;
        int prefixWidth = CellText.width(prefix);
        int width = Math.max(0, cols);
        String read = readingMode ? CellText.alignRight(READING_BADGE, Math.min(width, CellText.width(READING_BADGE))) : "";
        int bodyWidth = width - CellText.width(read);
        String status = dirty ? " *" : "";
        int nameCapacity = bodyWidth - prefixWidth - CellText.width(status);
        if (nameCapacity <= 0) {
            String compactStatus = dirty && bodyWidth > 0 ? "*" : "";
            String text = CellText.fit("", bodyWidth - CellText.width(compactStatus)) + compactStatus + read;
            return new TopBar(text, prefixWidth, 0, 0);
        }
        String file = DocumentCaption.fitPath(currentFile, nameCapacity);
        String text = CellText.fit(prefix + file + status, bodyWidth) + read;
        return new TopBar(text, prefixWidth, prefixWidth, prefixWidth + CellText.width(file));
    }

    int menuPrefixWidth() {
        return widget.preferredBarWidth() + CellText.width(MENU_SUFFIX);
    }

    record TopBar(String text, int menuPrefixWidth, int filenameStart, int filenameEnd) {
        TopBar(String text, int menuPrefixWidth) {
            this(text, menuPrefixWidth, 0, 0);
        }

        TopBar {
            Objects.requireNonNull(text, "text");
            if (menuPrefixWidth < 0 || filenameStart < 0 || filenameEnd < filenameStart
                || filenameEnd > CellText.width(text)) {
                throw new IllegalArgumentException("Invalid prepared top-bar ranges");
            }
        }
    }

    record TabItem(Path file, boolean dirty, boolean hasMatch, boolean searching, boolean awaitingAnswer, String qualifier) {
        TabItem(Path file, boolean dirty, boolean hasMatch, boolean searching, boolean awaitingAnswer) {
            this(file, dirty, hasMatch, searching, awaitingAnswer, "");
        }
        TabItem(Path file, boolean dirty, boolean hasMatch) {
            this(file, dirty, hasMatch, false, false);
        }
    }

    /** One immutable placement shared by paint, hit routing, state and cursor. */
    static final class Placement implements PlacedPointerCapture<MenuBar.Action<CommandInvocation>> {
        private final MenuBar.Placement<CommandInvocation> widgetPlacement;
        private final FocusContext context;
        private final List<Boolean> enabledMenus;

        private Placement(
            MenuBar.Placement<CommandInvocation> widgetPlacement,
            FocusContext context,
            List<Boolean> enabledMenus
        ) {
            this.widgetPlacement = Objects.requireNonNull(widgetPlacement, "widgetPlacement");
            this.context = Objects.requireNonNull(context, "context");
            this.enabledMenus = List.copyOf(enabledMenus);
        }

        boolean canOpen(CommandInvocation invocation) {
            int index = TopMenuController.menuIndex(invocation.id());
            return index >= 0 && index < enabledMenus.size() && enabledMenus.get(index);
        }

        @Override
        public Rect bounds() {
            return widgetPlacement.bounds();
        }

        @Override
        public boolean interactionReady() {
            return widgetPlacement.interactionReady();
        }

        FocusScope<String, MenuBar.Action<CommandInvocation>> captureScope() {
            return FocusScope.single(TopMenuView.class, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("menu", this, context.space(), false, context.enabled()));
        }

        @Override
        public boolean pointerCaptureActive() {
            return widgetPlacement.pointerCaptureActive();
        }

        @Override
        public InteractionResult<MenuBar.Action<CommandInvocation>> cancelPointerCapture(
            PointerCaptureCancellation reason
        ) {
            return widgetPlacement.cancelPointerCapture(reason);
        }

        MenuBar.State state() {
            return widgetPlacement.state();
        }

        Optional<Rect> popupBounds() {
            return widgetPlacement.popupBounds();
        }

        boolean enabled() {
            return context.enabled();
        }

        @Override
        public void paint(Canvas canvas, Theme theme) {
            widgetPlacement.paint(
                Objects.requireNonNull(canvas, "canvas"),
                Objects.requireNonNull(theme, "theme"),
                context.widgetState()
            );
        }

        @Override
        public void paint(Canvas canvas, Theme theme, WidgetState state) {
            widgetPlacement.paint(canvas, theme, state);
        }

        InteractionResult<MenuBar.Action<CommandInvocation>> handle(TuiInputEvent event) {
            return widgetPlacement.handle(Objects.requireNonNull(event, "event"), context);
        }

        @Override
        public InteractionResult<MenuBar.Action<CommandInvocation>> handle(TuiInputEvent event, FocusContext ignored) {
            return handle(event);
        }

        boolean contains(PointerEvent event) {
            Objects.requireNonNull(event, "event");
            return context.localPoint(event).filter(widgetPlacement::hit).isPresent();
        }

        Optional<Point> cursorPosition() {
            return widgetPlacement.cursorPosition(context)
                .flatMap(context.space()::terminalPoint);
        }
    }

    private MenuBar.Menu<CommandInvocation> menu(
        String label,
        int mnemonicGraphemeIndex,
        List<EntrySpec> specs
    ) {
        return new MenuBar.Menu<>(
            label,
            mnemonicGraphemeIndex,
            prepareEntries(specs)
        );
    }

    private static List<EntrySpec> fileEntries(UiSessionState ui, ActiveSurface surface) {
        var entries = new ArrayList<>(List.of(
            item(TAB_NEW, "New"),
            item(DOCUMENT_OPEN, "Open..."),
            item(TuinkCommand.DOCUMENT_OPEN_ENCODING, "Open with encoding..."),
            separator(),
            item(DOCUMENT_SAVE, "Save"),
            item(DOCUMENT_SAVE_AS, "Save As..."),
            item(TuinkCommand.DOCUMENT_UPDATE_EXTERNAL, "Update from disk", surface.allows(TuinkCommand.DOCUMENT_UPDATE_EXTERNAL)),
            item(TuinkCommand.DOCUMENT_FORMAT, "Format...", !surface.preview()),
            item(TuinkCommand.DOCUMENT_REOPEN_ENCODING, "Reopen with encoding...", !surface.preview()),
            separator(),
            item(TuinkCommand.DOCUMENT_RECOVER_DRAFTS, "Recover drafts..."),
            separator(),
            item(APP_QUIT, "Quit")
        ));
        if (ui.deletedFileAvailable) entries.add(7, item(TuinkCommand.DOCUMENT_RESTORE_DELETED, "Restore deleted file", ui.deletedFileRestoreEnabled, 'r'));
        return List.copyOf(entries);
    }

    private static List<EntrySpec> gitEntries(UiSessionState ui) {
        return List.of(
            item(TuinkCommand.GIT_OPEN, "Changes", ui.gitAvailable, 's'),
            item(TuinkCommand.GIT_BRANCHES, "Branches & Tags", ui.gitAvailable, 'b'),
            item(TuinkCommand.GIT_HISTORY, "History", ui.gitAvailable, 'h'),
            item(TuinkCommand.FILE_HISTORY, "File history", ui.gitFileHistoryAvailable, 'f'),
            separator(),
            item(TuinkCommand.GIT_OPEN_ROOT, "Open repository in Files", ui.gitAvailable || ui.gitFileHistoryAvailable, 'o'),
            item(TuinkCommand.GIT_REFRESH, "Refresh", ui.gitAvailable || ui.gitFileHistoryAvailable, 'r')
        );
    }

    private static List<EntrySpec> editEntries(ActiveSurface surface) {
        boolean writable = surface.editableField() || surface.documentWritable();
        boolean documentWritable = surface.documentWritable();
        return List.of(
            item(EDIT_UNDO, "Undo", surface.allows(EDIT_UNDO)),
            item(EDIT_REDO, "Redo", surface.allows(EDIT_REDO)),
            separator(),
            item(EDIT_CUT, "Cut", writable),
            item(EDIT_COPY, "Copy"),
            item(EDIT_PASTE, "Paste", writable),
            separator(),
            item(TuinkCommand.VIEW_PREVIEW_COPY_SOURCE, "Copy block source", surface.preview()),
            item(TuinkCommand.VIEW_PREVIEW_COPY_TABLE_TSV, "Copy table as TSV", surface.preview()),
            separator(),
            item(EDIT_SELECT_ALL, "Select All"),
            item(EDIT_TOGGLE_LINE_COMMENT, "Toggle Line Comment", documentWritable),
            separator(),
            item(SEARCH_OPEN, "Find")
        );
    }

    private static List<EntrySpec> notesEntries(UiSessionState ui, ActiveSurface surface) {
        var sidebar = ui.sidebar;
        boolean mode = sidebar.notesMode();
        boolean available = mode && ui.notesAvailable;
        boolean idle = !sidebar.mutating && !surface.windowIoBusy();
        var selected = sidebar.focused && sidebar.notesFocused() ? sidebar.notes.selectedNote() : null;
        // A document-origin command is resolved by the owner, independently of the palette's last selected row.
        boolean target = available && idle && (selected != null || !sidebar.focused);
        var preferences = sidebar.notes.preferences();
        return List.of(
            item(TuinkCommand.NOTES_OPEN_FOLDER, "Open notes folder...", idle),
            item(TuinkCommand.NOTES_USE_CURRENT_FOLDER, "Use current folder...", idle && ui.project.root() != null),
            item(TuinkCommand.NOTES_TOGGLE_AUTOMATIC, checked(ui.notesAutomatic) + " Expand Notes automatically",
                ui.notesAvailable && idle),
            separator(),
            item(TuinkCommand.NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS, checked(ui.notesMarkdownOpenBothTabsSetting) + " Open both Markdown tabs"),
            item(TuinkCommand.NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW, checked(ui.notesMarkdownOpenInPreviewSetting) + " Open Markdown in Preview"),
            item(TuinkCommand.NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE, checked(ui.notesMarkdownReplaceTabOnToggleSetting) + " Replace Markdown tab on Ctrl+P"),
            separator(),
            item(TuinkCommand.NOTES_CREATE, "New note...", available && idle && sidebar.notes.scope().group() != NotesPanel.Group.TRASH),
            item(TuinkCommand.NOTES_PROPERTIES, "Note properties...", target),
            item(TuinkCommand.NOTES_TOGGLE_FAVORITE, selected == null ? "Favorite" : checked(selected.favorite()) + " Favorite", target),
            item(TuinkCommand.NOTES_ATTACHMENTS, "Attachments...", target),
            item(TuinkCommand.NOTES_TRASH, "Move to Trash", target && (selected == null || !selected.deleted())),
            item(TuinkCommand.NOTES_RESTORE, "Restore", target && (selected == null || selected.deleted())),
            item(TuinkCommand.NOTES_DELETE_PERMANENTLY, "Delete permanently...", target && (selected == null || selected.deleted())),
            separator(),
            item(TuinkCommand.NOTES_SEARCH, "Find in notes...", available),
            item(TuinkCommand.NOTES_OVERVIEW, "Focus notes overview", available),
            item(TuinkCommand.NOTES_REFRESH, "Refresh notes", available),
            separator(),
            item(TuinkCommand.NOTES_SORT_TITLE, checked(preferences.sort() == NotesPanel.Sort.TITLE) + " Sort by title", available),
            item(TuinkCommand.NOTES_SORT_CREATED, checked(preferences.sort() == NotesPanel.Sort.CREATED) + " Sort by created", available),
            item(TuinkCommand.NOTES_SORT_MODIFIED, checked(preferences.sort() == NotesPanel.Sort.MODIFIED) + " Sort by modified", available),
            item(TuinkCommand.NOTES_SORT_REVERSE, checked(preferences.descending()) + " Descending order", available),
            item(TuinkCommand.NOTES_TOGGLE_DATES, checked(preferences.dates()) + " Show note dates", available),
            separator(),
            item(TuinkCommand.NOTES_FOLDER_SETTINGS, "Folder settings...", available && idle),
            item(TuinkCommand.NOTES_EXIT_MODE, "Focus files", mode)
        );
    }

    private static List<EntrySpec> viewEntries(UiSessionState ui, ActiveSurface surface, String themeLabel,
        dev.tuink.tui.flow.TextViewPreferences.Feature page) {
        if (page != null) {
            var entries = new ArrayList<EntrySpec>();
            entries.add(item(TuinkCommand.VIEW_TEXT_BACK, "[<] View: " + page.label()));
            entries.add(separator());
            for (var view : dev.tuink.tui.flow.TextViewPreferences.View.values()) {
                var options = ui.textOptions(view);
                entries.add(new EntrySpec(new CommandInvocation(TuinkCommand.VIEW_TEXT_TOGGLE.id(),
                    java.util.Map.of("feature", page.name(), "view", view.name())),
                    checked(options.enabled(page)) + " " + view.label(), options.available(page), false, 0));
            }
            return List.copyOf(entries);
        }
        boolean wrapLines = ui.wrapLinesSetting;
        GutterDiffMode gutterDiff = ui.gutterDiffModeSetting == null
            ? GutterDiffMode.MYERS : ui.gutterDiffModeSetting;
        return List.of(
            item(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW, surface.preview() ? "MD Source" : "MD Preview"),
            item(TuinkCommand.EXPLORER_FOCUS, "Files", 'l'),
            item(TuinkCommand.PROJECT_SEARCH_OPEN, "Project search", 'j'),
            item(TuinkCommand.FILE_HISTORY, "History", ui.fileHistoryAvailable),
            item(TuinkCommand.VIEW_REVEAL_SOURCE, "Open source", 'u'),
            item(TuinkCommand.EXPLORER_TOGGLE, checked(ui.sidebar.visible) + " Show sidebar", 'o'),
            item(SETTINGS_TOGGLE_READING_MODE, checked(ui.readingModeSetting) + " Reading mode"),
            item(TuinkCommand.VIEW_TOGGLE_LOG, checked(surface.logMode()) + " Log"),
            separator(),
            item(TuinkCommand.VIEW_PALETTES_SINGLE, checked(ui.sidebar.layout() == dev.tuink.tui.flow.PalettePreferences.Layout.SINGLE) + " Palette layout: Single"),
            item(TuinkCommand.VIEW_PALETTES_EQUAL, checked(ui.sidebar.layout() == dev.tuink.tui.flow.PalettePreferences.Layout.EQUAL) + " Palette layout: Equal"),
            item(TuinkCommand.VIEW_PALETTES_CUSTOM, checked(ui.sidebar.layout() == dev.tuink.tui.flow.PalettePreferences.Layout.CUSTOM) + " Palette layout: Custom"),
            separator(),
            item(VIEW_TOGGLE_LINE_WRAP, checked(wrapLines) + " Wrap Lines"),
            item(VIEW_TOGGLE_WORD_WRAP, checked(ui.wrapWordsSetting) + " Wrap by words", wrapLines),
            separator(),
            item(VIEW_TOGGLE_TAB_BAR, checked(ui.showTabBarSetting) + " Show Tab Bar"),
            item(VIEW_TOGGLE_DOCUMENT_PATH, checked(ui.showDocumentPathSetting) + " Document Path"),
            textOptionsItem(dev.tuink.tui.flow.TextViewPreferences.Feature.BRACKET_PAIR),
            textOptionsItem(dev.tuink.tui.flow.TextViewPreferences.Feature.SELECTION_MATCHES),
            textOptionsItem(dev.tuink.tui.flow.TextViewPreferences.Feature.CURSOR_COLUMN),
            textOptionsItem(dev.tuink.tui.flow.TextViewPreferences.Feature.ACTIVE_LINE_NUMBER),
            textOptionsItem(dev.tuink.tui.flow.TextViewPreferences.Feature.LINE_NUMBERS),
            item(VIEW_TOGGLE_WHITESPACE, checked(ui.visibleWhitespaceSetting) + " Visible tabs/spaces"),
            item(VIEW_TOGGLE_SYNTAX, checked(ui.syntaxHighlightingSetting) + " Syntax highlighting"),
            item(VIEW_TOGGLE_RAINBOW_BRACKETS, checked(ui.rainbowBracketsSetting) + " Rainbow brackets"),
            item(TuinkCommand.VIEW_DIFF_UNIFIED, checked(ui.diffLayoutSetting == dev.tuink.tui.flow.DiffLayout.UNIFIED) + " Diff layout: Unified"),
            item(TuinkCommand.VIEW_DIFF_PARALLEL, checked(ui.diffLayoutSetting == dev.tuink.tui.flow.DiffLayout.PARALLEL) + " Diff layout: Parallel"),
            item(VIEW_CYCLE_GUTTER_DIFF, "[>] Gutter diff: " + gutterDiff.label()),
            item(VIEW_CYCLE_THEME, "[>] Theme: " + themeLabel),
            separator(),
            item(TuinkCommand.VIEW_PREVIEW_FOLLOW_LINK, "Follow internal link", surface.preview()),
            item(TuinkCommand.VIEW_PREVIEW_NEXT_HEADING, "Next heading", surface.preview()),
            item(TuinkCommand.VIEW_PREVIEW_PREVIOUS_HEADING, "Previous heading", surface.preview())
        );
    }

    private static List<EntrySpec> explorerEntries(UiSessionState ui, ActiveSurface surface) {
        var explorer = ui.sidebar;
        boolean open = explorer.root() != null;
        boolean idle = !explorer.mutating && !surface.windowIoBusy();
        var selection = explorer.selectedEntry();
        boolean actionable = selection != null && (selection.kind() == dev.tuiframe.explorer.file.FileTreeModel.Kind.FILE
            || selection.kind() == dev.tuiframe.explorer.file.FileTreeModel.Kind.DIRECTORY);
        boolean create = open && actionable && !selection.virtual() && idle;
        boolean selectedChild = create && !explorer.selectedRoot();
        if (selection != null && selection.virtual() && selection.kind() == dev.tuiframe.explorer.file.FileTreeModel.Kind.FILE) return List.of(
            item(TuinkCommand.EXPLORER_OPEN_DELETED, "Open last saved version", idle),
            item(TuinkCommand.EXPLORER_DIFF_DELETED, "Show deletion Diff", idle),
            item(TuinkCommand.EXPLORER_RESTORE_DELETED, "Restore to working tree", idle),
            separator(), item(TuinkCommand.EXPLORER_REFRESH, "Refresh", idle));
        String width = switch (explorer.preferredWidth) {
            case 24 -> "Narrow (24)";
            case 30 -> "Normal (30)";
            case 40 -> "Wide (40)";
            default -> "Custom (" + explorer.preferredWidth + ")";
        };
        return List.of(
            item(TuinkCommand.FOLDER_OPEN, "Open folder...", !explorer.mutating),
            item(TuinkCommand.FOLDER_CLOSE, "Close folder", open && !explorer.mutating),
            item(TuinkCommand.PROJECT_SEARCH_IN_FOLDER, "Find in this folder", open && selection != null && selection.directory(), 'n'),
            separator(),
            item(TuinkCommand.EXPLORER_NEW_FILE, "Create file...", create),
            item(TuinkCommand.EXPLORER_NEW_DIRECTORY, "Create folder...", create),
            item(TuinkCommand.EXPLORER_RENAME, "Rename...", selectedChild),
            item(TuinkCommand.EXPLORER_COPY, "Copy...", create && selection.path().getFileName() != null),
            item(TuinkCommand.EXPLORER_MOVE, "Move...", selectedChild),
            item(TuinkCommand.EXPLORER_TRASH, "Move to Trash...", selectedChild),
            item(TuinkCommand.EXPLORER_DELETE, "Delete permanently...", selectedChild),
            separator(),
            item(TuinkCommand.EXPLORER_UNDO, explorer.undoLabel(), idle && explorer.canUndo()),
            item(TuinkCommand.EXPLORER_REDO, explorer.redoLabel(), idle && explorer.canRedo()),
            separator(),
            item(TuinkCommand.EXPLORER_REFRESH, "Refresh explorer", open && idle),
            item(TuinkCommand.EXPLORER_TOGGLE_HIDDEN, checked(explorer.tree == null ? ui.showHiddenExplorerSetting
                : explorer.tree.showHiddenFiles()) + " Show hidden files and folders", idle && !explorer.notesFocused()),
            item(TuinkCommand.EXPLORER_TOGGLE_COMPACT_SIZES, checked(ui.showExplorerSizesSetting) + " Show compact sizes", idle && !explorer.notesFocused()),
            item(TuinkCommand.EXPLORER_TOGGLE, checked(explorer.visible) + " Show sidebar"),
            item(TuinkCommand.EXPLORER_FOCUS, "Focus explorer"),
            item(TuinkCommand.EXPLORER_CYCLE_WIDTH, "[>] Width: " + width)
        );
    }

    private static List<EntrySpec> tabEntries(
        List<TabItem> tabs,
        int activeTabIndex,
        CommandRouter commandRouter
    ) {
        ArrayList<EntrySpec> entries = new ArrayList<>(5 + tabs.size());
        entries.add(item(TAB_NEW, "New Tab"));
        entries.add(item(TAB_CLOSE, "Close Tab"));
        entries.add(item(TAB_NEXT, "Next Tab"));
        entries.add(item(TAB_PREVIOUS, "Previous Tab"));
        entries.add(item(TuinkCommand.DOCUMENT_DISMISS_DELETED_NOTICE, "Dismiss file warning"));
        entries.add(separator());
        for (int index = 0; index < tabs.size(); index++) {
            TabItem tab = Objects.requireNonNull(tabs.get(index), "tab");
            String marker = index == activeTabIndex ? "> " : "   ";
            String title = TabBarView.formatTabTitle(tab.file(), tab.dirty(), tab.hasMatch(),
                tab.searching(), tab.awaitingAnswer(), tab.qualifier());
            entries.add(new EntrySpec(
                commandRouter.tabActivationInvocation(index),
                marker + title,
                true,
                false,
                0
            ));
        }
        return List.copyOf(entries);
    }

    private static List<EntrySpec> settingsEntries(UiSessionState ui, ActiveSurface surface,
        TopMenuController.SettingsPage page) {
        return switch (page) {
            case MAIN -> settingsEntries(ui, surface);
            case RESOURCE_MODES -> resourceModeEntries(ui);
            case LOG_OPTIONS -> logOptionsEntries(ui);
            case LOG_AUTO_THRESHOLDS -> logAutoThresholdEntries(ui);
            case LOG_REFRESH_INTERVALS -> logRefreshIntervalEntries(ui);
        };
    }

    private static List<EntrySpec> settingsEntries(UiSessionState ui, ActiveSurface surface) {
        TabInsertMode insertMode = ui.tabInsertModeSetting == null ? TabInsertMode.AUTO : ui.tabInsertModeSetting;
        return List.of(
            item(SETTINGS_TOGGLE_CONFIRM_ON_CLOSE, checked(ui.confirmOnCloseSetting) + " Confirm on close"),
            item(TuinkCommand.SETTINGS_RESOURCE_MODE, "[>] Resource mode: " + resourceModeLabel(ui.resourceModeSetting)),
            item(TuinkCommand.SETTINGS_LOG_MODE, "[>] Log mode"),
            item(TuinkCommand.PROJECT_SEARCH_SETTINGS, "Search...", 'j'),
            separator(),
            item(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY, checked(ui.localHistorySetting) + " Local history (session)"),
            item(TuinkCommand.SETTINGS_TOGGLE_AUTO_RELOAD_UNMODIFIED, checked(ui.autoReloadUnmodifiedFilesSetting) + " Auto reload unmodified files"),
            item(TuinkCommand.SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER, checked(ui.autoRefreshExplorerSetting) + " Auto refresh explorer"),
            item(SETTINGS_TOGGLE_MOUSE, checked(ui.mouseModeSetting && surface.mouseAvailable()) + " Mouse mode"),
            item(TuinkCommand.SETTINGS_TOGGLE_DRAG_SELECTED_TEXT, checked(ui.dragSelectedTextSetting) + " Drag selected text"),
            item(SETTINGS_TOGGLE_RIGHT_CLICK_CLIPBOARD, checked(ui.rightClickClipboardSetting) + " Right-click: copy/paste"),
            item(TuinkCommand.SETTINGS_TOGGLE_FILE_HISTORY_NOTIFICATIONS,
                checked(ui.showFileHistoryNotificationsSetting) + " File Undo/Redo notifications"),
            separator(),
            item(SETTINGS_TOGGLE_SMART_HOME_END, checked(ui.smartHomeEndSetting) + " Smart Home/End"),
            item(SETTINGS_TOGGLE_AUTO_INDENT, checked(ui.autoIndentSetting) + " Auto indent"),
            item(SETTINGS_TOGGLE_AUTO_PAIRS, checked(ui.autoPairsSetting) + " Autopairs"),
            item(SETTINGS_TOGGLE_AUTO_LIST, checked(ui.autoListSetting) + " Auto list"),
            item(VIEW_CYCLE_TAB_WIDTH, "[>] Tab width: " + ui.tabWidthSetting),
            item(SETTINGS_CYCLE_TAB_INSERT_MODE, "[>] Tab insert mode: " + insertMode.label()),
            separator(),
            item(SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS, checked(ui.markdownOpenBothTabsSetting) + " Open both Markdown tabs", true),
            item(SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW, checked(ui.markdownOpenInPreviewSetting) + " Open Markdown in Preview", true),
            item(TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE, checked(ui.markdownReplaceTabOnToggleSetting) + " Replace Markdown tab on Ctrl+P", true),
            item(SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX, checked(ui.markdownCodeHighlightingSetting) + " MD code syntax"),
            item(SETTINGS_TOGGLE_MARKDOWN_VISUAL_COPY, checked(ui.markdownVisualCopySetting) + " MD copy as displayed")
        );
    }

    private static List<EntrySpec> resourceModeEntries(UiSessionState ui) {
        return List.of(
            item(TuinkCommand.SETTINGS_RESOURCE_AUTO, checked(ui.resourceModeSetting == ResourceMode.AUTO) + " Auto"),
            item(TuinkCommand.SETTINGS_RESOURCE_MEMORY, checked(ui.resourceModeSetting == ResourceMode.MEMORY) + " Save memory"),
            item(TuinkCommand.SETTINGS_RESOURCE_TIME, checked(ui.resourceModeSetting == ResourceMode.TIME) + " Save time"),
            separator(),
            item(TuinkCommand.MENU_SETTINGS, "[<] Settings")
        );
    }

    private static String resourceModeLabel(ResourceMode mode) {
        return switch (mode == null ? ResourceMode.AUTO : mode) {
            case AUTO -> "Auto";
            case MEMORY -> "Save memory";
            case TIME -> "Save time";
        };
    }

    private static List<EntrySpec> logOptionsEntries(UiSessionState ui) {
        String threshold = ui.logAutoThresholdMiBSetting == 0 ? "Disabled" : ui.logAutoThresholdMiBSetting + " MiB";
        return List.of(
            item(TuinkCommand.SETTINGS_LOG_AUTO_THRESHOLD, "[>] Auto above: " + threshold),
            item(TuinkCommand.SETTINGS_LOG_REFRESH_INTERVAL, "[>] Refresh: " + ui.logRefreshIntervalMsSetting + " ms"),
            separator(),
            item(TuinkCommand.MENU_SETTINGS, "[<] Settings")
        );
    }

    private static List<EntrySpec> logAutoThresholdEntries(UiSessionState ui) {
        int threshold = ui.logAutoThresholdMiBSetting;
        return List.of(
            item(TuinkCommand.SETTINGS_LOG_AUTO_DISABLED, checked(threshold == 0) + " Disabled"),
            item(TuinkCommand.SETTINGS_LOG_AUTO_100_MIB, checked(threshold == 100) + " 100 MiB"),
            item(TuinkCommand.SETTINGS_LOG_AUTO_250_MIB, checked(threshold == 250) + " 250 MiB"),
            item(TuinkCommand.SETTINGS_LOG_AUTO_500_MIB, checked(threshold == 500) + " 500 MiB"),
            item(TuinkCommand.SETTINGS_LOG_AUTO_1000_MIB, checked(threshold == 1000) + " 1000 MiB"),
            separator(),
            item(TuinkCommand.SETTINGS_LOG_MODE, "[<] Log mode")
        );
    }

    private static List<EntrySpec> logRefreshIntervalEntries(UiSessionState ui) {
        int interval = ui.logRefreshIntervalMsSetting;
        return List.of(
            item(TuinkCommand.SETTINGS_LOG_REFRESH_100_MS, checked(interval == 100) + " 100 ms"),
            item(TuinkCommand.SETTINGS_LOG_REFRESH_250_MS, checked(interval == 250) + " 250 ms"),
            item(TuinkCommand.SETTINGS_LOG_REFRESH_500_MS, checked(interval == 500) + " 500 ms"),
            item(TuinkCommand.SETTINGS_LOG_REFRESH_1000_MS, checked(interval == 1000) + " 1000 ms"),
            item(TuinkCommand.SETTINGS_LOG_REFRESH_2000_MS, checked(interval == 2000) + " 2000 ms"),
            separator(),
            item(TuinkCommand.SETTINGS_LOG_MODE, "[<] Log mode")
        );
    }

    private static List<EntrySpec> helpEntries() {
        return List.of(
            item(HELP_KEY_HINTS, "Keyboard hints"),
            item(HELP_LICENSES, "Licenses"),
            item(HELP_AUTHOR, "About")
        );
    }

    private static EntrySpec textOptionsItem(dev.tuink.tui.flow.TextViewPreferences.Feature feature) {
        return new EntrySpec(new CommandInvocation(TuinkCommand.VIEW_TEXT_OPTIONS.id(),
            java.util.Map.of("feature", feature.name())), "[>] " + feature.label(), true, false, 0);
    }

    private static EntrySpec item(TuinkCommand command, String label) {
        return item(command, label, true);
    }

    private static EntrySpec item(TuinkCommand command, String label, boolean enabled) {
        return item(command, label, enabled, 0);
    }

    private static EntrySpec item(TuinkCommand command, String label, int preferredMnemonic) {
        return item(command, label, true, preferredMnemonic);
    }

    private static EntrySpec item(TuinkCommand command, String label, boolean enabled, int preferredMnemonic) {
        return new EntrySpec(CommandInvocation.of(command.id()), label, enabled, false, preferredMnemonic);
    }

    private static EntrySpec separator() {
        return new EntrySpec(null, SEPARATOR, false, true, 0);
    }

    private static String checked(boolean checked) {
        return checked ? "[x]" : "[ ]";
    }

    private List<MenuBar.Entry<CommandInvocation>> prepareEntries(List<EntrySpec> specs) {
        ArrayList<MenuBar.Entry<CommandInvocation>> result = new ArrayList<>(specs.size());
        Set<Integer> usedMnemonics = new HashSet<>();
        for (EntrySpec spec : specs) {
            if (spec.separator()) {
                result.add(new MenuBar.Separator<>());
                continue;
            }
            boolean enabled = spec.enabled() && TuinkCommand.fromId(spec.value().id()).map(surface::allows).orElse(true);
            int mnemonic = enabled
                ? mnemonicGraphemeIndex(spec.label(), usedMnemonics, spec.preferredMnemonic())
                : -1;
            String shortcut = switch (TuinkCommand.fromId(spec.value().id()).orElse(null)) {
                case EXPLORER_TRASH -> "Delete";
                case EXPLORER_DELETE -> "Shift+Delete";
                case null, default -> commandRouter.shortcutFor(spec.value());
            };
            result.add(new MenuBar.Item<>(spec.value(), spec.label(), mnemonic, enabled,
                PathPresentation.LABEL_POLICY, shortcut));
        }
        return List.copyOf(result);
    }

    private static int mnemonicGraphemeIndex(String label, Set<Integer> used, int preferred) {
        List<TerminalText.Grapheme> graphemes = TerminalText.graphemes(label);
        int textStart = textStartOffset(label);
        ArrayList<MnemonicCandidate> candidates = new ArrayList<>();
        for (int index = 0; index < graphemes.size(); index++) {
            TerminalText.Grapheme grapheme = graphemes.get(index);
            if (grapheme.end() <= textStart) {
                continue;
            }
            int letterOffset = firstLetterOffset(label, Math.max(textStart, grapheme.start()), grapheme.end());
            if (letterOffset < 0) {
                continue;
            }
            int codePoint = label.codePointAt(letterOffset);
            boolean wordStart = letterOffset == textStart
                || !Character.isLetter(label.codePointBefore(letterOffset));
            candidates.add(new MnemonicCandidate(index, Character.toLowerCase(codePoint), wordStart));
        }
        // Sidebar commands use free letters so they do not take document-menu mnemonics.
        for (MnemonicCandidate candidate : candidates) {
            if (candidate.key() == preferred && used.add(candidate.key())) return candidate.graphemeIndex();
        }
        for (MnemonicCandidate candidate : candidates) {
            if (candidate.wordStart() && used.add(candidate.key())) {
                return candidate.graphemeIndex();
            }
        }
        for (MnemonicCandidate candidate : candidates) {
            if (used.add(candidate.key())) {
                return candidate.graphemeIndex();
            }
        }
        return -1;
    }

    private static int textStartOffset(String text) {
        if (!text.startsWith("[")) {
            return 0;
        }
        int close = text.indexOf("] ");
        return close >= 0 && close + 2 < text.length() ? close + 2 : 0;
    }

    private static int firstLetterOffset(String text, int start, int end) {
        for (int offset = start; offset < end;) {
            int codePoint = text.codePointAt(offset);
            if (Character.isLetter(codePoint)) {
                return offset;
            }
            offset += Character.charCount(codePoint);
        }
        return -1;
    }

    private record EntrySpec(
        CommandInvocation value,
        String label,
        boolean enabled,
        boolean separator,
        int preferredMnemonic
    ) {
        private EntrySpec {
            Objects.requireNonNull(label, "label");
            if (separator == (value != null)) {
                throw new IllegalArgumentException("separator and command item are mutually exclusive");
            }
        }
    }

    private record MnemonicCandidate(int graphemeIndex, int key, boolean wordStart) {
    }
}
