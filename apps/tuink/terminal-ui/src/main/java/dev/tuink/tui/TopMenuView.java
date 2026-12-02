package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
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
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_LINE_WRAP;
import static dev.tuink.tui.command.TuinkCommand.VIEW_TOGGLE_RAINBOW_BRACKETS;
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
            menu(" File", 2, openMenuIndex == TopMenuController.FILE_INDEX ? fileEntries(ui, surface) : List.of()),
            menu(" Explorer", 2, openMenuIndex == TopMenuController.EXPLORER_INDEX
                ? explorerEntries(ui, surface) : List.of()),
            menu(" Tabs", 1, openMenuIndex == TopMenuController.TABS_INDEX
                ? tabEntries(tabSnapshot, activeTabIndex, requiredRouter) : List.of()),
            menu(" Edit", 1, openMenuIndex == TopMenuController.EDIT_INDEX ? editEntries(surface) : List.of()),
            new MenuBar.Menu<>(" Git", 1, openMenuIndex == TopMenuController.GIT_INDEX
                ? prepareEntries(gitEntries(ui)) : List.of(),
                ui.gitAvailable || ui.gitFileHistoryAvailable || ui.gitOperation.available()),
            menu(" Notes", 1, openMenuIndex == TopMenuController.NOTES_INDEX ? notesEntries(ui, surface) : List.of()),
            menu(" View", 1, openMenuIndex == TopMenuController.VIEW_INDEX
                ? viewEntries(ui, surface, normalizedTheme) : List.of()),
            menu(" Settings", 1, openMenuIndex == TopMenuController.SETTINGS_INDEX
                ? settingsEntries(ui, surface) : List.of()),
            menu(" Help", 1, openMenuIndex == TopMenuController.HELP_INDEX ? helpEntries() : List.of())
        );
        this.widget = new MenuBar<>(menus, requiredState);
    }

    static TopMenuView build(UiSessionState ui, List<TabItem> tabs, int activeTabIndex,
        String themeLabel, CommandRouter commandRouter, MenuBar.State state, ActiveSurface surface) {
        return new TopMenuView(ui, tabs, activeTabIndex, themeLabel, commandRouter, state, surface);
    }

    static TopMenuView buildForController(UiSessionState ui, List<TabItem> tabs, int activeTabIndex,
        String themeLabel, CommandRouter commandRouter, TopMenuController controller, ActiveSurface surface) {
        Objects.requireNonNull(controller, "controller");
        return new TopMenuView(ui, tabs, activeTabIndex, themeLabel, commandRouter,
            controller.state(), surface);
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
        return List.of(
            item(TAB_NEW, "New"),
            item(DOCUMENT_OPEN, "Open..."),
            item(TuinkCommand.DOCUMENT_OPEN_ENCODING, "Open with encoding..."),
            separator(),
            item(DOCUMENT_SAVE, "Save"),
            item(DOCUMENT_SAVE_AS, "Save As..."),
            separator(),
            item(TuinkCommand.DOCUMENT_UPDATE_EXTERNAL, "Update from disk", surface.allows(TuinkCommand.DOCUMENT_UPDATE_EXTERNAL)),
            item(TuinkCommand.DOCUMENT_RESTORE_DELETED, "Restore deleted file", ui.deletedFileAvailable && ui.deletedFileRestoreEnabled, 'r'),
            item(TuinkCommand.DOCUMENT_DISMISS_DELETED_NOTICE, "Dismiss file warning", ui.deletedWarningAvailable),
            submenu("file-versions","History version actions",versionEntries(ui.gitSelection,ui.gitWriteBusy)),
            separator(),
            item(TuinkCommand.DOCUMENT_FORMAT, "Encoding & line endings...", !surface.preview()),
            item(TuinkCommand.DOCUMENT_REOPEN_ENCODING, "Reopen with encoding...", !surface.preview()),
            separator(),
            item(TuinkCommand.GIT_CLONE,"Clone repository...",!ui.gitWriteBusy),
            item(TuinkCommand.GIT_INIT,"Create repository...",!ui.gitWriteBusy),
            separator(),
            item(TuinkCommand.DOCUMENT_RECOVER_DRAFTS, "Recover drafts..."),
            separator(),
            item(APP_QUIT, "Quit")
        );
    }

    private static boolean localGitRead(UiSessionState ui){return (ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy;}
    private static boolean localGitIdle(UiSessionState ui){return localGitRead(ui)&&(ui.gitMergeState==null||!ui.gitMergeState.active());}
    private static List<EntrySpec> gitWorktreeEntries(UiSessionState ui){return List.of(
        item(TuinkCommand.GIT_WORKTREES,"List / Open...",localGitRead(ui)),
        item(TuinkCommand.GIT_WORKTREE_CREATE,"Create...",localGitIdle(ui)),
        separator(),
        item(TuinkCommand.GIT_WORKTREE_MOVE,"Move...",localGitIdle(ui)),
        item(TuinkCommand.GIT_WORKTREE_LOCK,"Lock...",localGitIdle(ui)),
        item(TuinkCommand.GIT_WORKTREE_UNLOCK,"Unlock...",localGitIdle(ui)),
        item(TuinkCommand.GIT_WORKTREE_REMOVE,"Remove...",localGitIdle(ui)),
        separator(),
        item(TuinkCommand.GIT_WORKTREE_REPAIR,"Repair...",localGitIdle(ui)),
        item(TuinkCommand.GIT_WORKTREE_PRUNE,"Prune preview...",localGitIdle(ui))
    );}
    private static List<EntrySpec> gitBisectEntries(UiSessionState ui){boolean active=localGitRead(ui)&&ui.gitMergeState!=null&&ui.gitMergeState.kind()==dev.tuink.project.git.RepositoryMerge.Kind.BISECT;return List.of(
        item(TuinkCommand.GIT_BISECT_STATUS,"Status...",localGitRead(ui)),
        item(TuinkCommand.GIT_BISECT_START,"Start...",localGitIdle(ui)),
        separator(),
        item(TuinkCommand.GIT_BISECT_GOOD,"Good...",active),
        item(TuinkCommand.GIT_BISECT_BAD,"Bad...",active),
        item(TuinkCommand.GIT_BISECT_SKIP,"Skip...",active),
        item(TuinkCommand.GIT_BISECT_RUN,"Run tests...",active),
        separator(),
        item(TuinkCommand.GIT_BISECT_RESET,"Reset...",active)
    );}
    private static List<EntrySpec> gitEntries(UiSessionState ui) {
        return List.of(
            item(TuinkCommand.GIT_OPEN, "Changes", ui.gitAvailable, 's'),
            item(TuinkCommand.GIT_BRANCHES, "Branches & Tags", ui.gitAvailable, 'b'),
            item(TuinkCommand.GIT_HISTORY, "Repository history", ui.gitAvailable, 'h'),
            item(TuinkCommand.FILE_HISTORY, "File history", ui.gitFileHistoryAvailable, 'f'),
            separator(),
            gitSelectionEntries(ui.gitSelection, ui.gitWriteBusy, ui.gitOperation.canCheck()),
            submenu("git-prepare", "Prepare changes", gitPrepareEntries(ui)),
            item(TuinkCommand.GIT_COMMIT, "Commit...", (ui.gitAvailable || ui.gitFileHistoryAvailable) && !ui.gitWriteBusy, 'm'),
            item(TuinkCommand.GIT_AMEND,"Amend HEAD...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
            submenu("git-inspect","Inspect history",List.of(
                item(TuinkCommand.GIT_COMPARE_COMMITS,"Compare trees...",ui.gitAvailable||ui.gitFileHistoryAvailable),
                item(TuinkCommand.GIT_HISTORY_FILTERS,"History filters...",ui.gitAvailable||ui.gitFileHistoryAvailable),
                item(TuinkCommand.GIT_CLEAR_HISTORY_FILTERS,"Clear history filters",ui.gitHistoryFiltersActive),
                item(TuinkCommand.GIT_SEARCH_CHANGED_TEXT,"Search changed text...",localGitRead(ui)),
                item(TuinkCommand.GIT_VERIFY_SIGNATURE,"Verify signature...",localGitRead(ui)),
                separator(),
                marked(CommandInvocation.of(TuinkCommand.GIT_BLAME_TOGGLE.id()),"Blame column",ui.gitBlameAvailable,0,
                    ui.gitBlameEnabled?MenuBar.Indicator.CHECKED:MenuBar.Indicator.UNCHECKED),
                item(TuinkCommand.GIT_BLAME_DETAILS,"Show line commit",ui.gitBlameLineAvailable),
                item(TuinkCommand.GIT_BLAME_PREVIOUS,"Open previous revision",ui.gitBlamePreviousAvailable)
            )),
            gitRefEntries(ui.gitSelection,ui.gitWriteBusy),
            submenu("git-stash","Stash",gitStashEntries(ui)),
            submenu("git-replay","Replay history",List.of(
                item(TuinkCommand.GIT_CHERRY_PICK,"Cherry-pick...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy&&(ui.gitMergeState==null||!ui.gitMergeState.active())),
                item(TuinkCommand.GIT_REVERT,"Revert...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy&&(ui.gitMergeState==null||!ui.gitMergeState.active())),
                separator(),
                item(TuinkCommand.GIT_REBASE,"Rebase...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy&&(ui.gitMergeState==null||!ui.gitMergeState.active())),
                item(TuinkCommand.GIT_INTERACTIVE_REBASE,"Interactive rebase...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy&&(ui.gitMergeState==null||!ui.gitMergeState.active())),
                item(TuinkCommand.GIT_REBASE_PRESERVE,"Rebase preserving merges...",localGitIdle(ui))
            )),
            submenu("git-recovery","Recover history",List.of(
                item(TuinkCommand.GIT_REFLOG,"Reflog...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_RESET,"Reset HEAD...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy&&(ui.gitMergeState==null||!ui.gitMergeState.active()))
            )),
            submenu("git-worktrees","Worktrees",gitWorktreeEntries(ui)),
            submenu("git-patches","Patches",List.of(
                item(TuinkCommand.GIT_EXPORT_PATCH,"Export patch...",localGitRead(ui)),
                item(TuinkCommand.GIT_IMPORT_PATCH,"Import patch...",localGitIdle(ui)),
                separator(),
                item(TuinkCommand.GIT_EXPORT_COMMITS,"Export commits...",localGitRead(ui)),
                item(TuinkCommand.GIT_APPLY_SERIES,"Apply commit series...",localGitIdle(ui))
            )),
            item(TuinkCommand.GIT_IGNORE,"Add to .gitignore...",localGitRead(ui)),
            submenu("git-submodules","Submodules",List.of(
                item(TuinkCommand.GIT_SUBMODULES,"List / Open...",localGitRead(ui)),
                item(TuinkCommand.GIT_SUBMODULE_INIT,"Initialize...",localGitIdle(ui)),
                item(TuinkCommand.GIT_SUBMODULE_UPDATE,"Update...",localGitIdle(ui)),
                item(TuinkCommand.GIT_SUBMODULE_OPEN,"Open selected folder",localGitRead(ui)&&ui.gitSubmoduleSelected))),
            submenu("git-lfs","Git LFS",List.of(
                item(TuinkCommand.GIT_LFS_STATUS,"Status...",localGitRead(ui)),
                item(TuinkCommand.GIT_LFS_TRACK,"Track...",localGitIdle(ui)),
                item(TuinkCommand.GIT_LFS_UNTRACK,"Untrack...",localGitIdle(ui)),
                separator(),item(TuinkCommand.GIT_LFS_FETCH,"Fetch...",localGitIdle(ui)),
                item(TuinkCommand.GIT_LFS_PULL,"Pull...",localGitIdle(ui)))),
            submenu("git-bisect","Bisect",gitBisectEntries(ui)),
            submenu("git-merge","Merge & conflicts",gitMergeEntries(ui)),
            submenu("git-network","Remote",List.of(
                item(TuinkCommand.GIT_FETCH,"Fetch...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_FETCH_ALL,"Fetch all...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_PULL_MERGE,"Pull (Merge)...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_PULL_REBASE,"Pull (Rebase)...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_PULL_FF,"Pull (Fast-forward only)...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_PUSH,"Push...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_PUSH_LEASE,"Push with lease...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_PUSH_TAGS,"Push tags...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                separator(),
                item(TuinkCommand.GIT_DELETE_REMOTE_BRANCH,"Delete remote branch...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_DELETE_REMOTE_TAG,"Delete remote tag...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                separator(),
                item(TuinkCommand.GIT_REMOTES,"Remotes...",ui.gitAvailable||ui.gitFileHistoryAvailable),
                item(TuinkCommand.GIT_REMOTE_ADD,"Add remote...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_REMOTE_EDIT,"Edit selected remote...",ui.gitRemoteEditable&&!ui.gitWriteBusy),
                item(TuinkCommand.GIT_REMOTE_REMOVE,"Remove local remote...",ui.gitRemoteEditable&&!ui.gitWriteBusy)
            )),
            gitOperationEntries(ui),
            separator(),
            item(TuinkCommand.GIT_OPEN_ROOT, "Open repository in Files", ui.gitAvailable || ui.gitFileHistoryAvailable, 'o'),
            item(TuinkCommand.GIT_REFRESH, "Refresh", ui.gitAvailable || ui.gitFileHistoryAvailable, 'r')
        );
    }

    private static EntrySpec gitRefEntries(GitSelectionActions.Menu selection,boolean busy) {
        var ref=selection.refTarget();var entries=new ArrayList<EntrySpec>();
        entries.add(information(ref==null?"Select a branch, tag or commit":ref.label()));entries.add(separator());
        for(var action:dev.tuink.project.git.RepositoryRefs.Action.values()) {
            boolean visible=ref!=null&&switch(action) {
                case NEW_BRANCH,CREATE_TAG->true;case TRACK->ref.remote();case DELETE_TAG->ref.tag();default->ref.local();
            };
            if(visible)entries.add(marked(selection.refInvocation(action),action.label()+"...",!busy,0,MenuBar.Indicator.NONE));
        }
        return new EntrySpec(null,"Branch and tag actions",ref!=null,'t',"git-refs",entries,MenuBar.Indicator.NONE);
    }

    private static EntrySpec gitSelectionEntries(GitSelectionActions.Menu selection, boolean writeBusy, boolean unknownResult) {
        var entries = new ArrayList<EntrySpec>();
        entries.add(information(selection.target()));
        if (!selection.repository().isEmpty()) entries.add(information(selection.repository()));
        if (!selection.status().isEmpty()) entries.add(information(selection.status()));
        if (selection.stageVisible()) entries.add(information(writeBusy
            ? unknownResult ? "Check the previous Git result before retrying" : "A Git operation is in progress"
            : "Stage uses saved bytes; dirty documents offer a version choice"));
        entries.add(separator());
        entries.add(marked(selection.invocation(TuinkCommand.GIT_SELECTION_OPEN), selection.openLabel(),
            selection.openEnabled(), 'o', MenuBar.Indicator.NONE));
        if (selection.mergeBaseEnabled()) entries.add(marked(selection.invocation(TuinkCommand.GIT_SELECTION_MERGE_BASE),
            "Compare from merge base", true, 'b', MenuBar.Indicator.NONE));
        if (selection.stageVisible()) entries.add(marked(selection.invocation(TuinkCommand.GIT_STAGE_FILE),
            "Stage file...", selection.stageEnabled() && !writeBusy, 's', MenuBar.Indicator.NONE));
        if (selection.unstageVisible()) entries.add(marked(selection.invocation(TuinkCommand.GIT_UNSTAGE),
            "Unstage file", selection.unstageEnabled() && !writeBusy, 'u', MenuBar.Indicator.NONE));
        if (selection.stageVisible()) entries.add(marked(selection.invocation(TuinkCommand.GIT_STAGE_SAVED),
            "Stage saved version", selection.stageEnabled() && !writeBusy, 'v', MenuBar.Indicator.NONE));
        entries.addAll(contentEntries(selection,writeBusy));
        return new EntrySpec(null, "Actions for selection", selection.available(), 'a',
            GitSelectionActions.MENU_KEY, entries, MenuBar.Indicator.NONE);
    }

    private static List<EntrySpec> contentEntries(GitSelectionActions.Menu selection,boolean busy) {
        var entries=new ArrayList<EntrySpec>();
        for(var action:selection.actions()) entries.add(marked(new CommandInvocation(TuinkCommand.GIT_CONTENT_ACTION.id(),
            java.util.Map.of("selection",selection.token(),"action",action.id())),action.label(),action.enabled()&&!busy,0,MenuBar.Indicator.NONE));
        return entries;
    }
    private static List<EntrySpec> filteredContentEntries(GitSelectionActions.Menu selection,boolean busy,java.util.function.Predicate<GitSelectionActions.ContentAction> predicate) {
        var entries=new ArrayList<EntrySpec>();
        for(var action:selection.actions())if(predicate.test(action))entries.add(marked(new CommandInvocation(TuinkCommand.GIT_CONTENT_ACTION.id(),
            java.util.Map.of("selection",selection.token(),"action",action.id())),action.label(),action.enabled()&&!busy,0,MenuBar.Indicator.NONE));
        return entries;
    }
    private static List<EntrySpec> versionEntries(GitSelectionActions.Menu selection,boolean busy) {
        return filteredContentEntries(selection,busy,a->a.id().startsWith("use-")||a.id().startsWith("restore-")||a.id().startsWith("version-details-"));
    }
    private static List<EntrySpec> gitPrepareEntries(UiSessionState ui) {
        var entries=new ArrayList<EntrySpec>();
        entries.add(item(TuinkCommand.GIT_STAGE_ALL,"Stage all saved changes...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy));
        entries.add(item(TuinkCommand.GIT_UNSTAGE_ALL,"Unstage all...",(ui.gitAvailable||ui.gitFileHistoryAvailable)&&!ui.gitWriteBusy));
        var prepared=filteredContentEntries(ui.gitSelection,ui.gitWriteBusy,a->a.id().startsWith("stage-")||a.id().startsWith("unstage-")||a.id().startsWith("restore-"));
        if(!prepared.isEmpty()){entries.add(separator());entries.addAll(prepared);}
        return entries;
    }

    private static EntrySpec mergeToggle(TuinkCommand command,String label,boolean enabled,boolean checked){return marked(CommandInvocation.of(command.id()),label,enabled,0,checked?MenuBar.Indicator.CHECKED:MenuBar.Indicator.UNCHECKED);}
    private static List<EntrySpec> gitStashEntries(UiSessionState ui) {
        boolean repo=ui.gitAvailable||ui.gitFileHistoryAvailable,write=repo&&!ui.gitWriteBusy&&!ui.gitOperation.canCheck();
        boolean apply=write&&(ui.gitMergeState==null||!ui.gitMergeState.active());
        return List.of(item(TuinkCommand.GIT_STASH_LIST,"Stashes...",repo),item(TuinkCommand.GIT_STASH_CREATE,"Create...",apply),separator(),
            item(TuinkCommand.GIT_STASH_VIEW,"View selected",ui.gitStashSelected),item(TuinkCommand.GIT_STASH_APPLY,"Apply...",ui.gitStashSelected&&apply),
            item(TuinkCommand.GIT_STASH_APPLY_DROP,"Apply and drop...",ui.gitStashSelected&&apply),item(TuinkCommand.GIT_STASH_BRANCH,"Create branch from stash...",ui.gitStashSelected&&apply),
            separator(),item(TuinkCommand.GIT_STASH_DROP,"Drop...",ui.gitStashSelected&&write));
    }
    private static List<EntrySpec> gitMergeEntries(UiSessionState ui){
        boolean repo=ui.gitAvailable||ui.gitFileHistoryAvailable,write=!ui.gitWriteBusy,conflict=ui.gitMergeConflict;
        return List.of(item(TuinkCommand.GIT_MERGE,"Merge...",repo&&write&&(ui.gitMergeState==null||!ui.gitMergeState.active())),item(TuinkCommand.GIT_CONFLICTS,"Conflicts...",repo),item(TuinkCommand.GIT_CONFLICT_REFRESH,"Refresh conflict",conflict),separator(),
            item(TuinkCommand.GIT_MERGE_PREVIOUS,"Previous block",ui.gitMergeView&&ui.gitMergeBlocks>0),item(TuinkCommand.GIT_MERGE_NEXT,"Next block",ui.gitMergeView&&ui.gitMergeBlocks>0),
            item(TuinkCommand.GIT_MERGE_USE_CURRENT,"Use current block",ui.gitMergeView&&ui.gitMergeBlocks>0),item(TuinkCommand.GIT_MERGE_USE_INCOMING,"Use incoming block",ui.gitMergeView&&ui.gitMergeBlocks>0),item(TuinkCommand.GIT_MERGE_USE_BOTH,UiSymbols.label("Use both · current then incoming"),ui.gitMergeView&&ui.gitMergeBlocks>0),separator(),
            item(TuinkCommand.GIT_CONFLICT_BASE,"Open Base",conflict),item(TuinkCommand.GIT_CONFLICT_CURRENT,"Open Current",conflict),item(TuinkCommand.GIT_CONFLICT_INCOMING,"Open Incoming",conflict),separator(),
            item(TuinkCommand.DOCUMENT_SAVE,"Save Result",ui.gitMergeView),item(TuinkCommand.GIT_RESOLVE_SAVED,"Mark saved Result resolved...",conflict&&ui.gitMergeSaved&&write),item(TuinkCommand.GIT_RESOLVE_CURRENT,"Use current file and stage...",conflict&&ui.gitMergeCurrent&&write),item(TuinkCommand.GIT_RESOLVE_INCOMING,"Use incoming file and stage...",conflict&&ui.gitMergeIncoming&&write),item(TuinkCommand.GIT_RESOLVE_DELETE,"Delete file and stage...",conflict&&ui.gitMergeCanResolve&&write),separator(),
            submenu("git-merge-layout","Merge layout",List.of(mergeToggle(TuinkCommand.GIT_MERGE_AUTO,"Auto",ui.gitMergeView,ui.gitMergeLayout==GitMergeView.Layout.AUTO),mergeToggle(TuinkCommand.GIT_MERGE_PARALLEL,"Side by side",ui.gitMergeView,ui.gitMergeLayout==GitMergeView.Layout.SIDE_BY_SIDE),mergeToggle(TuinkCommand.GIT_MERGE_STACKED,"Stacked",ui.gitMergeView,ui.gitMergeLayout==GitMergeView.Layout.STACKED))),item(TuinkCommand.GIT_MERGE_EXIT,"Close Merge inputs",ui.gitMergeView));
    }
    private static EntrySpec gitOperationEntries(UiSessionState ui) {
        var operation=ui.gitOperation;var nativeState=ui.gitMergeState;boolean repo=ui.gitAvailable||ui.gitFileHistoryAvailable;
        var entries = new ArrayList<EntrySpec>();
        entries.add(information(nativeState==null?"Repository state: Refresh to inspect":nativeState.label()+UiSymbols.label(" · ")+nativeState.conflicts().size()+" unresolved"));
        entries.add(item(TuinkCommand.GIT_STATE_DETAILS,"Inspect repository operation...",repo));
        entries.add(item(TuinkCommand.GIT_CONFLICTS,"Conflicts...",repo));
        entries.add(item(TuinkCommand.GIT_CONTINUE,nativeState!=null&&nativeState.kind()==dev.tuink.project.git.RepositoryMerge.Kind.MERGE?"Commit merge...":"Continue...",nativeState!=null&&nativeState.canContinue()&&!ui.gitWriteBusy));
        entries.add(item(TuinkCommand.GIT_SKIP,"Skip...",nativeState!=null&&nativeState.canSkip()&&!ui.gitWriteBusy));
        entries.add(item(TuinkCommand.GIT_ABORT,"Abort...",nativeState!=null&&nativeState.canAbort()&&!ui.gitWriteBusy));
        entries.add(separator());
        entries.add(information(operation.available() ? "Target: " + operation.target() : "No Git operation"));
        if (operation.available()) entries.add(information(operation.message()));
        entries.add(separator());
        var arguments = java.util.Map.of("operation", operation.id());
        entries.add(marked(new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(), arguments),
            "Operation details", operation.available(), 'd', MenuBar.Indicator.NONE));
        entries.add(marked(new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(), arguments),
            "Stop", operation.canStop(), 's', MenuBar.Indicator.NONE));
        entries.add(marked(new CommandInvocation(TuinkCommand.GIT_OPERATION_CHECK.id(), arguments),
            "Check result", operation.canCheck(), 'c', MenuBar.Indicator.NONE));
        return new EntrySpec(null, "Current operation", repo||operation.available(), 'c', "git-operation", entries, MenuBar.Indicator.NONE);
    }

    private static List<EntrySpec> editEntries(ActiveSurface surface) {
        boolean writable = surface.editableField() || surface.documentWritable();
        return List.of(
            item(EDIT_UNDO, "Undo", surface.allows(EDIT_UNDO)),
            item(EDIT_REDO, "Redo", surface.allows(EDIT_REDO)),
            separator(),
            item(EDIT_CUT, "Cut", writable),
            item(EDIT_COPY, "Copy"),
            item(EDIT_PASTE, "Paste", writable),
            submenu("copy-special", "Copy special", List.of(
                item(TuinkCommand.VIEW_PREVIEW_COPY_SOURCE, "Block source", surface.preview()),
                item(TuinkCommand.VIEW_PREVIEW_COPY_TABLE_TSV, "Table as TSV", surface.preview()))),
            separator(),
            item(EDIT_SELECT_ALL, "Select All"),
            item(EDIT_TOGGLE_LINE_COMMENT, "Toggle Line Comment", surface.documentWritable()),
            item(TuinkCommand.EDIT_AUTOFORMAT, "Autoformat indentation", surface.allows(TuinkCommand.EDIT_AUTOFORMAT)),
            submenu("document-navigation", "Navigate", List.of(
                item(TuinkCommand.LANGUAGE_SYMBOLS, "Document symbols...", surface.allows(TuinkCommand.LANGUAGE_SYMBOLS)),
                item(TuinkCommand.LANGUAGE_NEXT_SYMBOL, "Next symbol", surface.allows(TuinkCommand.LANGUAGE_NEXT_SYMBOL)),
                item(TuinkCommand.LANGUAGE_PREVIOUS_SYMBOL, "Previous symbol", surface.allows(TuinkCommand.LANGUAGE_PREVIOUS_SYMBOL)),
                item(TuinkCommand.LANGUAGE_DEFINITION, "Go to local definition", surface.allows(TuinkCommand.LANGUAGE_DEFINITION)),
                item(TuinkCommand.LANGUAGE_REFERENCE, "Open referenced file", surface.allows(TuinkCommand.LANGUAGE_REFERENCE)))),
            separator(),
            item(SEARCH_OPEN, "Find..."),
            item(TuinkCommand.PROJECT_SEARCH_OPEN, "Find in project...")
        );
    }

    private static List<EntrySpec> notesEntries(UiSessionState ui, ActiveSurface surface) {
        var sidebar = ui.sidebar;
        boolean mode = sidebar.notesMode();
        boolean available = mode && ui.notesAvailable;
        boolean idle = !sidebar.mutating && !surface.windowIoBusy();
        var selected = sidebar.focused && sidebar.notesFocused() ? sidebar.notes.selectedNote() : null;
        boolean target = available && idle && (selected != null || !sidebar.focused);
        var preferences = sidebar.notes.preferences();
        return List.of(
            item(TuinkCommand.NOTES_CREATE, "New note...", available && idle && sidebar.notes.scope().group() != dev.tuink.notes.NoteGroups.Group.TRASH),
            item(TuinkCommand.NOTES_PROPERTIES, "Note properties...", target),
            selected == null ? item(TuinkCommand.NOTES_TOGGLE_FAVORITE, "Favorite", target)
                : toggle(TuinkCommand.NOTES_TOGGLE_FAVORITE, "Favorite", selected.favorite(), target),
            item(TuinkCommand.NOTES_ATTACHMENTS, "Attachments...", target),
            separator(),
            item(TuinkCommand.NOTES_SEARCH, "Find in notes...", available),
            item(TuinkCommand.NOTES_OVERVIEW, "Focus notes overview", available),
            item(TuinkCommand.NOTES_REFRESH, "Refresh notes", available),
            separator(),
            submenu("sort", "Sort", List.of(
                choice(TuinkCommand.NOTES_SORT_TITLE, "Title", preferences.sort() == dev.tuink.notes.NoteGroups.Sort.TITLE, available),
                choice(TuinkCommand.NOTES_SORT_CREATED, "Created", preferences.sort() == dev.tuink.notes.NoteGroups.Sort.CREATED, available),
                choice(TuinkCommand.NOTES_SORT_MODIFIED, "Modified", preferences.sort() == dev.tuink.notes.NoteGroups.Sort.MODIFIED, available),
                separator(),
                toggle(TuinkCommand.NOTES_SORT_REVERSE, "Descending order", preferences.descending(), available))),
            submenu("options", "Options", List.of(
                toggle(TuinkCommand.NOTES_TOGGLE_DATES, "Show note dates", preferences.dates(), available),
                toggle(TuinkCommand.NOTES_TOGGLE_AUTOMATIC, "Expand Notes automatically", ui.notesAutomatic, ui.notesAvailable && idle))),
            submenu("markdown", "Markdown opening", List.of(
                toggle(TuinkCommand.NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS, "Open both tabs", ui.notesMarkdownOpenBothTabsSetting),
                toggle(TuinkCommand.NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW, "Open in Preview", ui.notesMarkdownOpenInPreviewSetting),
                toggle(TuinkCommand.NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE, "Replace tab on Ctrl+P", ui.notesMarkdownReplaceTabOnToggleSetting))),
            submenu("folder", "Folder", List.of(
                item(TuinkCommand.NOTES_OPEN_FOLDER, "Open notes folder...", idle),
                item(TuinkCommand.NOTES_USE_CURRENT_FOLDER, "Use current folder...", idle && ui.project.root() != null),
                item(TuinkCommand.NOTES_FOLDER_SETTINGS, "Folder settings...", available && idle),
                separator(),
                item(TuinkCommand.NOTES_EXIT_MODE, "Focus files", mode))),
            separator(),
            item(TuinkCommand.NOTES_TRASH, "Move to Trash", target && (selected == null || !selected.deleted())),
            item(TuinkCommand.NOTES_RESTORE, "Restore", target && (selected == null || selected.deleted())),
            item(TuinkCommand.NOTES_DELETE_PERMANENTLY, "Delete permanently...", target && (selected == null || selected.deleted()))
        );
    }

    private static List<EntrySpec> viewEntries(UiSessionState ui, ActiveSurface surface, String themeLabel) {
        GutterDiffMode gutterDiff = ui.gutterDiffModeSetting == null ? GutterDiffMode.MYERS : ui.gutterDiffModeSetting;
        var themes = new ArrayList<EntrySpec>();
        for (var theme : dev.tuink.tui.style.UiStyles.Theme.values())
            themes.add(valueChoice(VIEW_CYCLE_THEME, theme.label(), theme.name(), theme.label().equals(themeLabel)));
        var gutterModes = new ArrayList<EntrySpec>();
        for (var mode : GutterDiffMode.values())
            gutterModes.add(valueChoice(VIEW_CYCLE_GUTTER_DIFF, mode.label(), mode.name(), mode == gutterDiff));
        return List.of(
            toggle(TuinkCommand.EXPLORER_TOGGLE, "Show sidebar", ui.sidebar.visible, true, 'o'),
            submenu("palettes", "Palettes", List.of(
                item(TuinkCommand.EXPLORER_FOCUS, "Files", 'l'),
                item(TuinkCommand.PROJECT_SEARCH_OPEN, "Search", 'j'),
                item(TuinkCommand.FILE_HISTORY, "History", ui.fileHistoryAvailable),
                separator(),
                item(TuinkCommand.GIT_OPEN, "Git changes", ui.gitAvailable),
                item(TuinkCommand.GIT_BRANCHES, "Git branches & tags", ui.gitAvailable),
                item(TuinkCommand.NOTES_OVERVIEW, "Notes", ui.notesAvailable && ui.sidebar.notesMode()))),
            submenu("palette-layout", "Palette layout", List.of(
                choice(TuinkCommand.VIEW_PALETTES_SINGLE, "Single", ui.sidebar.layout() == dev.tuink.tui.flow.PalettePreferences.Layout.SINGLE),
                choice(TuinkCommand.VIEW_PALETTES_EQUAL, "Equal", ui.sidebar.layout() == dev.tuink.tui.flow.PalettePreferences.Layout.EQUAL),
                choice(TuinkCommand.VIEW_PALETTES_CUSTOM, "Custom", ui.sidebar.layout() == dev.tuink.tui.flow.PalettePreferences.Layout.CUSTOM))),
            submenu("interface", "Interface", List.of(
                toggle(VIEW_TOGGLE_TAB_BAR, "Show tab bar", ui.showTabBarSetting),
                toggle(VIEW_TOGGLE_DOCUMENT_PATH, "Document path", ui.showDocumentPathSetting),
                submenu("theme", "Theme", themes))),
            separator(),
            submenu("wrapping", "Line wrapping", List.of(
                toggle(VIEW_TOGGLE_LINE_WRAP, "Wrap lines", ui.wrapLinesSetting, true, 'w'),
                toggle(VIEW_TOGGLE_WORD_WRAP, "Wrap by words", ui.wrapWordsSetting, ui.wrapLinesSetting))),
            textOptionsItem(ui, dev.tuink.tui.flow.TextViewPreferences.Feature.LINE_NUMBERS),
            textOptionsItem(ui, dev.tuink.tui.flow.TextViewPreferences.Feature.ACTIVE_LINE_NUMBER),
            textOptionsItem(ui, dev.tuink.tui.flow.TextViewPreferences.Feature.CURSOR_COLUMN),
            textOptionsItem(ui, dev.tuink.tui.flow.TextViewPreferences.Feature.BRACKET_PAIR),
            textOptionsItem(ui, dev.tuink.tui.flow.TextViewPreferences.Feature.SELECTION_MATCHES),
            submenu("text-appearance", "Text appearance", List.of(
                submenu("whitespace", "Visible tabs/spaces",
                    java.util.Arrays.stream(dev.tuink.tui.flow.WhitespaceMode.values())
                        .map(mode -> valueChoice(VIEW_TOGGLE_WHITESPACE, mode.label(), mode.name(),
                            mode == ui.whitespaceModeSetting)).toList()),
                toggle(VIEW_TOGGLE_SYNTAX, "Syntax highlighting", ui.syntaxHighlightingSetting),
                toggle(VIEW_TOGGLE_RAINBOW_BRACKETS, "Rainbow brackets", ui.rainbowBracketsSetting),
                submenu("gutter-diff", "Gutter diff", gutterModes),
                submenu("ui-symbols", "UI symbols", List.of(
                    valueChoice(TuinkCommand.VIEW_UI_SYMBOLS, "Unicode", "UNICODE",
                        ui.textViews.uiSymbols() == dev.tuiframe.text.UiSymbols.UNICODE),
                    valueChoice(TuinkCommand.VIEW_UI_SYMBOLS, "ASCII", "ASCII",
                        ui.textViews.uiSymbols() == dev.tuiframe.text.UiSymbols.ASCII))))),
            separator(),
            submenu("markdown", "Markdown", List.of(
                item(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW, surface.preview() ? "Source" : "Preview"),
                item(TuinkCommand.VIEW_REVEAL_SOURCE, "Open source", 'u'),
                separator(),
                item(TuinkCommand.VIEW_PREVIEW_FOLLOW_LINK, "Follow internal link", surface.preview()),
                item(TuinkCommand.VIEW_PREVIEW_PREVIOUS_HEADING, "Previous heading", surface.preview()),
                item(TuinkCommand.VIEW_PREVIEW_NEXT_HEADING, "Next heading", surface.preview()))),
            submenu("diff-layout", "Diff layout", List.of(
                choice(TuinkCommand.VIEW_DIFF_UNIFIED, "Unified", ui.diffLayoutSetting == dev.tuink.tui.flow.DiffLayout.UNIFIED),
                choice(TuinkCommand.VIEW_DIFF_PARALLEL, "Parallel", ui.diffLayoutSetting == dev.tuink.tui.flow.DiffLayout.PARALLEL))),
            toggle(SETTINGS_TOGGLE_READING_MODE, "Reading mode", ui.readingModeSetting, true, 'r'),
            toggle(TuinkCommand.VIEW_TOGGLE_LOG, "Log mode", surface.logMode())
        );
    }

    private static List<EntrySpec> explorerEntries(UiSessionState ui, ActiveSurface surface) {
        var explorer = ui.sidebar;
        boolean open = explorer.root() != null;
        boolean idle = !explorer.mutating && !surface.windowIoBusy();
        var selection = explorer.selectedEntry();
        boolean actionable = selection != null && (selection.kind() == FileTreeModel.Kind.FILE || selection.kind() == FileTreeModel.Kind.DIRECTORY);
        boolean create = open && actionable && !selection.virtual() && idle;
        boolean selectedChild = create && !explorer.selectedRoot();
        boolean deleted = selection != null && selection.virtual() && selection.kind() == FileTreeModel.Kind.FILE && idle;
        var widths = new ArrayList<EntrySpec>();
        for (int width : new int[] {24, 30, 40}) {
            String name = switch (width) { case 24 -> "Narrow"; case 30 -> "Normal"; default -> "Wide"; };
            widths.add(valueChoice(TuinkCommand.EXPLORER_CYCLE_WIDTH, name + " (" + width + ")", Integer.toString(width), explorer.preferredWidth == width));
        }
        if (explorer.preferredWidth != 24 && explorer.preferredWidth != 30 && explorer.preferredWidth != 40)
            widths.add(valueChoice(TuinkCommand.EXPLORER_CYCLE_WIDTH, "Custom (" + explorer.preferredWidth + ")",
                Integer.toString(explorer.preferredWidth), true));
        return List.of(
            item(TuinkCommand.FOLDER_OPEN, "Open folder...", !explorer.mutating),
            item(TuinkCommand.FOLDER_CLOSE, "Close folder", open && !explorer.mutating),
            item(TuinkCommand.PROJECT_SEARCH_IN_FOLDER, "Find in this folder...", open && selection != null && selection.directory(), 'n'),
            separator(),
            item(TuinkCommand.EXPLORER_NEW_FILE, "Create file...", create),
            item(TuinkCommand.EXPLORER_NEW_DIRECTORY, "Create folder...", create),
            item(TuinkCommand.EXPLORER_RENAME, "Rename...", selectedChild),
            item(TuinkCommand.EXPLORER_COPY, "Copy...", create && selection.path().getFileName() != null),
            item(TuinkCommand.EXPLORER_MOVE, "Move...", selectedChild),
            submenu("deleted-file", "Deleted file", List.of(
                item(TuinkCommand.EXPLORER_OPEN_DELETED, "Open last saved version", deleted),
                item(TuinkCommand.EXPLORER_DIFF_DELETED, "Show deletion Diff", deleted),
                item(TuinkCommand.EXPLORER_RESTORE_DELETED, "Restore to working tree", deleted))),
            separator(),
            item(TuinkCommand.EXPLORER_UNDO, explorer.undoLabel(), idle && explorer.canUndo()),
            item(TuinkCommand.EXPLORER_REDO, explorer.redoLabel(), idle && explorer.canRedo()),
            separator(),
            item(TuinkCommand.EXPLORER_REFRESH, "Refresh explorer", open && idle),
            submenu("options", "Options", List.of(
                toggle(TuinkCommand.EXPLORER_TOGGLE_HIDDEN, "Show hidden files and folders",
                    explorer.tree == null ? ui.showHiddenExplorerSetting : explorer.tree.showHiddenFiles(), idle && !explorer.notesFocused()),
                toggle(TuinkCommand.EXPLORER_TOGGLE_COMPACT_SIZES, "Show compact sizes", ui.showExplorerSizesSetting, idle && !explorer.notesFocused()),
                toggle(TuinkCommand.SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER, "Refresh automatically", ui.autoRefreshExplorerSetting),
                submenu("width", "Width", widths))),
            separator(),
            item(TuinkCommand.EXPLORER_TRASH, "Move to Trash...", selectedChild),
            item(TuinkCommand.EXPLORER_DELETE, "Delete permanently...", selectedChild)
        );
    }

    private static List<EntrySpec> tabEntries(List<TabItem> tabs, int activeTabIndex, CommandRouter commandRouter) {
        ArrayList<EntrySpec> entries = new ArrayList<>();
        entries.add(item(TAB_CLOSE, "Close tab"));
        entries.add(separator());
        entries.add(item(TAB_NEXT, "Next tab"));
        entries.add(item(TAB_PREVIOUS, "Previous tab"));
        if (!tabs.isEmpty()) entries.add(separator());
        for (int index = 0; index < tabs.size(); index++) {
            TabItem tab = Objects.requireNonNull(tabs.get(index), "tab");
            String title = TabBarView.formatTabTitle(tab.file(), tab.dirty(), tab.hasMatch(),
                tab.searching(), tab.awaitingAnswer(), tab.qualifier());
            entries.add(marked(commandRouter.tabActivationInvocation(index), title, true, 0,
                index == activeTabIndex ? MenuBar.Indicator.SELECTED : MenuBar.Indicator.UNSELECTED));
        }
        return List.copyOf(entries);
    }

    private static List<EntrySpec> settingsEntries(UiSessionState ui, ActiveSurface surface) {
        TabInsertMode insertMode = ui.tabInsertModeSetting == null ? TabInsertMode.AUTO : ui.tabInsertModeSetting;
        var insertion = new ArrayList<EntrySpec>();
        for (var mode : TabInsertMode.values()) insertion.add(valueChoice(SETTINGS_CYCLE_TAB_INSERT_MODE, mode.label(), mode.name(), mode == insertMode));
        return List.of(
            submenu("documents", "Documents", List.of(
                toggle(SETTINGS_TOGGLE_CONFIRM_ON_CLOSE, "Confirm on close", ui.confirmOnCloseSetting),
                toggle(TuinkCommand.SETTINGS_TOGGLE_AUTO_RELOAD_UNMODIFIED, "Auto reload unmodified files", ui.autoReloadUnmodifiedFilesSetting),
                toggle(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY, "Local history (session)", ui.localHistorySetting),
                toggle(TuinkCommand.SETTINGS_TOGGLE_FILE_HISTORY_NOTIFICATIONS, "File Undo/Redo notifications", ui.showFileHistoryNotificationsSetting))),
            submenu("text-input", "Text input", List.of(
                toggle(SETTINGS_TOGGLE_SMART_HOME_END, "Smart Home/End", ui.smartHomeEndSetting),
                toggle(SETTINGS_TOGGLE_AUTO_INDENT, "Auto indent", ui.autoIndentSetting),
                toggle(SETTINGS_TOGGLE_AUTO_PAIRS, "Autopairs", ui.autoPairsSetting),
                toggle(SETTINGS_TOGGLE_AUTO_LIST, "Auto list", ui.autoListSetting),
                separator(),
                submenu("tab-width", "Tab width", List.of(valueChoice(VIEW_CYCLE_TAB_WIDTH, "2", "2", ui.tabWidthSetting == 2),
                    valueChoice(VIEW_CYCLE_TAB_WIDTH, "4", "4", ui.tabWidthSetting == 4))),
                submenu("tab-insertion", "Tab insertion", insertion))),
            submenu("mouse", "Mouse", List.of(
                toggle(SETTINGS_TOGGLE_MOUSE, "Mouse mode", ui.mouseModeSetting && surface.mouseAvailable()),
                toggle(TuinkCommand.SETTINGS_TOGGLE_DRAG_SELECTED_TEXT, "Drag selected text", ui.dragSelectedTextSetting),
                toggle(SETTINGS_TOGGLE_RIGHT_CLICK_CLIPBOARD, "Right-click: copy/paste", ui.rightClickClipboardSetting))),
            submenu("markdown", "Markdown", List.of(
                toggle(SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS, "Open both tabs", ui.markdownOpenBothTabsSetting),
                toggle(SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW, "Open in Preview", ui.markdownOpenInPreviewSetting),
                toggle(TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE, "Replace tab on Ctrl+P", ui.markdownReplaceTabOnToggleSetting),
                separator(),
                toggle(SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX, "Code syntax highlighting", ui.markdownCodeHighlightingSetting),
                toggle(SETTINGS_TOGGLE_MARKDOWN_VISUAL_COPY, "Copy as displayed", ui.markdownVisualCopySetting))),
            submenu("git-settings", "Git", gitSettingsEntries(ui)),
            item(TuinkCommand.PROJECT_SEARCH_SETTINGS, "Search...", 'j'),
            separator(),
            submenu(TopMenuController.RESOURCE_MODES, "Resource mode", List.of(
                choice(TuinkCommand.SETTINGS_RESOURCE_AUTO, "Auto", ui.resourceModeSetting == null || ui.resourceModeSetting == ResourceMode.AUTO),
                choice(TuinkCommand.SETTINGS_RESOURCE_MEMORY, "Save memory", ui.resourceModeSetting == ResourceMode.MEMORY),
                choice(TuinkCommand.SETTINGS_RESOURCE_TIME, "Save time", ui.resourceModeSetting == ResourceMode.TIME))),
            submenu(TopMenuController.LOG_OPTIONS, "Log mode options", List.of(
                submenu(TopMenuController.LOG_AUTO_THRESHOLDS, "Auto above: " + (ui.logAutoThresholdMiBSetting == 0 ? "Disabled" : ui.logAutoThresholdMiBSetting + " MiB"), logAutoThresholdEntries(ui)),
                submenu(TopMenuController.LOG_REFRESH_INTERVALS, "Refresh: " + ui.logRefreshIntervalMsSetting + " ms", logRefreshIntervalEntries(ui))))
        );
    }

    private static List<EntrySpec> gitSettingsEntries(UiSessionState ui) {
        var git = ui.gitPreferences;
        return List.of(
            item(TuinkCommand.SETTINGS_GIT_IDENTITY, "Identity...", ui.gitAvailable || ui.gitFileHistoryAvailable),
            item(TuinkCommand.SETTINGS_GIT_SIGNING,"Signing...",localGitRead(ui)),
            toggle(TuinkCommand.SETTINGS_TOGGLE_GIT_AUTO_STAGE, "Auto-stage on save",
                git.autoStage(ui.gitSettingsRepository), ui.gitSettingsRepository != null),
            submenu("git-refresh", "Refresh", List.of(
                item(TuinkCommand.GIT_REFRESH, "Refresh now"), separator(),
                valueChoice(TuinkCommand.SETTINGS_GIT_REFRESH, "Manual only", "0", git.refreshSeconds() == 0),
                valueChoice(TuinkCommand.SETTINGS_GIT_REFRESH, "Every 10 seconds", "10", git.refreshSeconds() == 10),
                valueChoice(TuinkCommand.SETTINGS_GIT_REFRESH, "Every 30 seconds", "30", git.refreshSeconds() == 30),
                valueChoice(TuinkCommand.SETTINGS_GIT_REFRESH, "Every minute", "60", git.refreshSeconds() == 60),
                valueChoice(TuinkCommand.SETTINGS_GIT_REFRESH, "Every 2 minutes", "120", git.refreshSeconds() == 120))),
            submenu("git-limits", "Limits", List.of(
                submenu("git-limit-entries", "Status and file lists", gitLimitChoices(TuinkCommand.SETTINGS_GIT_ENTRIES, git.maximumEntries(), " entries", 1000, 5000, 10000)),
                submenu("git-limit-history", "History", gitLimitChoices(TuinkCommand.SETTINGS_GIT_HISTORY, git.historyCommits(), " commits", 1000, 2000, 5000)),
                submenu("git-limit-diff", "Diff input", gitLimitChoices(TuinkCommand.SETTINGS_GIT_DIFF, git.diffKiB(), " KiB per side", 256, 512, 1024)),
                submenu("git-limit-log", "Operation output", gitLimitChoices(TuinkCommand.SETTINGS_GIT_LOG, git.logKiB(), " KiB per stream", 4, 16, 64)))),
            item(TuinkCommand.SETTINGS_GIT_CAPABILITIES, "Capabilities..."));
    }
    private static List<EntrySpec> gitLimitChoices(TuinkCommand command, int selected, String unit, int... values) {
        var entries = new ArrayList<EntrySpec>();
        for (int value : values) entries.add(valueChoice(command, value + unit, Integer.toString(value), value == selected));
        return List.copyOf(entries);
    }

    private static List<EntrySpec> logAutoThresholdEntries(UiSessionState ui) {
        return List.of(
            choice(TuinkCommand.SETTINGS_LOG_AUTO_DISABLED, "Disabled", ui.logAutoThresholdMiBSetting == 0),
            choice(TuinkCommand.SETTINGS_LOG_AUTO_100_MIB, "100 MiB", ui.logAutoThresholdMiBSetting == 100),
            choice(TuinkCommand.SETTINGS_LOG_AUTO_250_MIB, "250 MiB", ui.logAutoThresholdMiBSetting == 250),
            choice(TuinkCommand.SETTINGS_LOG_AUTO_500_MIB, "500 MiB", ui.logAutoThresholdMiBSetting == 500),
            choice(TuinkCommand.SETTINGS_LOG_AUTO_1000_MIB, "1000 MiB", ui.logAutoThresholdMiBSetting == 1000));
    }

    private static List<EntrySpec> logRefreshIntervalEntries(UiSessionState ui) {
        return List.of(
            choice(TuinkCommand.SETTINGS_LOG_REFRESH_100_MS, "100 ms", ui.logRefreshIntervalMsSetting == 100),
            choice(TuinkCommand.SETTINGS_LOG_REFRESH_250_MS, "250 ms", ui.logRefreshIntervalMsSetting == 250),
            choice(TuinkCommand.SETTINGS_LOG_REFRESH_500_MS, "500 ms", ui.logRefreshIntervalMsSetting == 500),
            choice(TuinkCommand.SETTINGS_LOG_REFRESH_1000_MS, "1000 ms", ui.logRefreshIntervalMsSetting == 1000),
            choice(TuinkCommand.SETTINGS_LOG_REFRESH_2000_MS, "2000 ms", ui.logRefreshIntervalMsSetting == 2000));
    }

    private static List<EntrySpec> helpEntries() {
        return List.of(item(HELP_KEY_HINTS, "Keyboard hints"), item(HELP_LICENSES, "Licenses"), item(HELP_AUTHOR, "About"));
    }

    private static EntrySpec textOptionsItem(UiSessionState ui, dev.tuink.tui.flow.TextViewPreferences.Feature feature) {
        var entries = new ArrayList<EntrySpec>();
        for (var view : dev.tuink.tui.flow.TextViewPreferences.View.values()) {
            var options = ui.textOptions(view);
            entries.add(marked(new CommandInvocation(TuinkCommand.VIEW_TEXT_TOGGLE.id(),
                java.util.Map.of("feature", feature.name(), "view", view.name())), view.label(), options.available(feature), 0,
                options.enabled(feature) ? MenuBar.Indicator.CHECKED : MenuBar.Indicator.UNCHECKED));
        }
        return submenu(TopMenuController.textOptionsKey(feature), feature.label(), entries);
    }

    private static EntrySpec item(TuinkCommand command, String label) { return item(command, label, true); }
    private static EntrySpec item(TuinkCommand command, String label, boolean enabled) { return item(command, label, enabled, 0); }
    private static EntrySpec item(TuinkCommand command, String label, int preferredMnemonic) { return item(command, label, true, preferredMnemonic); }
    private static EntrySpec item(TuinkCommand command, String label, boolean enabled, int preferredMnemonic) {
        return marked(CommandInvocation.of(command.id()), label, enabled, preferredMnemonic, MenuBar.Indicator.NONE);
    }
    private static EntrySpec marked(CommandInvocation command, String label, boolean enabled, int mnemonic, MenuBar.Indicator indicator) {
        return new EntrySpec(command, label, enabled, mnemonic, null, List.of(), indicator);
    }
    private static EntrySpec toggle(TuinkCommand command, String label, boolean checked) { return toggle(command, label, checked, true); }
    private static EntrySpec toggle(TuinkCommand command, String label, boolean checked, boolean enabled) { return toggle(command, label, checked, enabled, 0); }
    private static EntrySpec toggle(TuinkCommand command, String label, boolean checked, boolean enabled, int mnemonic) {
        return marked(CommandInvocation.of(command.id()), label, enabled, mnemonic,
            checked ? MenuBar.Indicator.CHECKED : MenuBar.Indicator.UNCHECKED);
    }
    private static EntrySpec choice(TuinkCommand command, String label, boolean selected) { return choice(command, label, selected, true); }
    private static EntrySpec choice(TuinkCommand command, String label, boolean selected, boolean enabled) {
        return marked(CommandInvocation.of(command.id()), label, enabled, 0,
            selected ? MenuBar.Indicator.SELECTED : MenuBar.Indicator.UNSELECTED);
    }
    private static EntrySpec valueChoice(TuinkCommand command, String label, String value, boolean selected) {
        return marked(new CommandInvocation(command.id(), java.util.Map.of("value", value)), label, true, 0,
            selected ? MenuBar.Indicator.SELECTED : MenuBar.Indicator.UNSELECTED);
    }
    private static EntrySpec submenu(String key, String label, List<EntrySpec> entries) {
        return new EntrySpec(null, label, true, 0, key, entries, MenuBar.Indicator.NONE);
    }
    private static EntrySpec separator() { return new EntrySpec(null, "", false, 0, null, List.of(), MenuBar.Indicator.NONE); }
    private static EntrySpec information(String label) { return new EntrySpec(null, label, false, 0, null, List.of(), MenuBar.Indicator.NONE); }

    private List<MenuBar.Entry<CommandInvocation>> prepareEntries(List<EntrySpec> specs) {
        ArrayList<MenuBar.Entry<CommandInvocation>> result = new ArrayList<>(specs.size());
        Set<Integer> usedMnemonics = new HashSet<>();
        for (EntrySpec spec : specs) {
            if (spec.separator()) { result.add(new MenuBar.Separator<>()); continue; }
            if (spec.value() == null && spec.key() == null) {
                result.add(new MenuBar.Label<>(spec.label(), PathPresentation.LABEL_POLICY));
                continue;
            }
            if (spec.key() != null) {
                var children = prepareEntries(spec.children());
                boolean enabled = spec.enabled();
                int mnemonic = enabled ? mnemonicGraphemeIndex(spec.label(), usedMnemonics, spec.preferredMnemonic()) : -1;
                result.add(new MenuBar.Submenu<>(spec.key(), spec.label(), mnemonic, enabled, children, PathPresentation.LABEL_POLICY));
                continue;
            }
            boolean enabled = spec.enabled() && TuinkCommand.fromId(spec.value().id()).map(surface::allows).orElse(true);
            int mnemonic = enabled ? mnemonicGraphemeIndex(spec.label(), usedMnemonics, spec.preferredMnemonic()) : -1;
            String shortcut = switch (TuinkCommand.fromId(spec.value().id()).orElse(null)) {
                case EXPLORER_TRASH -> "Delete";
                case EXPLORER_DELETE -> "Shift+Delete";
                case null, default -> commandRouter.shortcutFor(spec.value());
            };
            boolean keepOpen = spec.value().id().equals(TuinkCommand.VIEW_TEXT_TOGGLE.id());
            result.add(new MenuBar.Item<>(spec.value(), spec.label(), mnemonic, enabled,
                PathPresentation.LABEL_POLICY, shortcut, spec.indicator(), keepOpen));
        }
        return List.copyOf(result);
    }

    private static int mnemonicGraphemeIndex(String label, Set<Integer> used, int preferred) {
        List<TerminalText.Grapheme> graphemes = TerminalText.graphemes(label);
        int textStart = 0;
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

    private record EntrySpec(CommandInvocation value, String label, boolean enabled, int preferredMnemonic,
        String key, List<EntrySpec> children, MenuBar.Indicator indicator) {
        private EntrySpec {
            Objects.requireNonNull(label);
            children = List.copyOf(children);
            Objects.requireNonNull(indicator);
        }
        boolean separator() { return value == null && key == null && label.isEmpty(); }
    }

    private record MnemonicCandidate(int graphemeIndex, int key, boolean wordStart) {
    }
}
