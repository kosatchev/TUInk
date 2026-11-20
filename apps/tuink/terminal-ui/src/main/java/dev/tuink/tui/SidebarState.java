package dev.tuink.tui;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.explorer.Explorer;
import dev.tuiframe.explorer.file.FileTreeModel;
import dev.tuiframe.explorer.ui.FileTreeView;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.widget.*;
import dev.tuink.tui.flow.PalettePreferences;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;

/** Window-owned palette dock. Files, search and their controllers keep independent lifetimes. */
final class SidebarState implements AutoCloseable {
    enum Content { FOLDERS, SEARCH }
    private static final Object TREE_SCOPE = new Object(), NOTES_SCOPE = new Object(), DIVIDER_SCOPE = new Object(), HEIGHT_SCOPE = new Object();
    private final ProjectContext project;
    private final java.util.function.Supplier<dev.tuiframe.explorer.file.ExplorerOperations> fileOperations;
    final ProjectSearchPanel search = new ProjectSearchPanel();
    final NotesPanel notes = new NotesPanel();
    final NotesSearchPanel notesSearch = new NotesSearchPanel();
    private final PaletteModel palettes = new PaletteModel();
    private final EnumMap<PaletteModel.Mode, ModeLayout> layouts = new EnumMap<>(PaletteModel.Mode.class);
    private boolean notesMode;
    private boolean reorderable = true;
    private boolean showHiddenFiles;
    private boolean showCompactSizes;
    Content content = Content.FOLDERS, maximized;
    boolean headerFocused;
    Explorer tree;
    boolean visible, focused, mutating;
    int preferredWidth = 30;
    int insertionRow = -1;
    Splitter.State splitterState = Splitter.State.initial(), heightState = Splitter.State.initial();
    Placement placement, capturePlacement;

    SidebarState(ProjectContext project,
        java.util.function.Supplier<dev.tuiframe.explorer.file.ExplorerOperations> fileOperations) {
        this.project = java.util.Objects.requireNonNull(project);
        this.fileOperations = java.util.Objects.requireNonNull(fileOperations);
        layouts.put(PaletteModel.Mode.NOTES, new ModeLayout(30, Content.FOLDERS, null, true, false));
    }
    private record ModeLayout(int width, Content content, Content maximized, boolean visible, boolean headerFocused) {}
    private PaletteModel.Mode mode() { return notesMode ? PaletteModel.Mode.NOTES : PaletteModel.Mode.FILES; }
    private PaletteModel.Palette palette(Content id) { return palettes.palette(mode(), id); }
    boolean notesMode() { return notesMode; }
    void reorderable(boolean enabled) {
        if (reorderable == enabled) return;
        reorderable = enabled;
        insertionRow = -1;
        for (var mode : PaletteModel.Mode.values())
            for (var palette : palettes.active(mode)) palette.header = palette.header.idle();
    }
    void showCompactSizes(boolean enabled) {
        showCompactSizes = enabled;
        if (tree != null) tree.setShowCompactSizes(enabled);
    }
    void showHiddenFiles(boolean enabled) {
        showHiddenFiles = enabled;
        if (tree != null) tree.setShowHiddenFiles(enabled);
    }
    void notesMode(boolean enabled) {
        if (notesMode == enabled) return;
        boolean hadFocus = focused;
        closeMenus(); layouts.put(mode(), captureLayout()); notesMode = enabled;
        applyLayout(layouts.get(mode())); focused = hadFocus && visible;
        placement = null; capturePlacement = null; insertionRow = -1;
        splitterState = Splitter.State.initial(); heightState = Splitter.State.initial();
    }
    private ModeLayout captureLayout() { return new ModeLayout(preferredWidth, content, maximized, visible, headerFocused); }
    private void applyLayout(ModeLayout layout) {
        preferredWidth = layout.width(); content = layout.content(); maximized = layout.maximized();
        visible = layout.visible(); headerFocused = layout.headerFocused();
    }
    Path root() { return project.root(); }
    boolean canUndo() { return !notesMode && tree != null && !mutating && tree.operations().canUndo(); }
    boolean canRedo() { return !notesMode && tree != null && !mutating && tree.operations().canRedo(); }
    String undoLabel() { return tree == null ? "Undo" : tree.operations().undoLabel(); }
    String redoLabel() { return tree == null ? "Redo" : tree.operations().redoLabel(); }
    FileTreeModel.Entry selectedEntry() { return notesMode || tree == null ? null : tree.selectedEntry(); }
    boolean selectedRoot() { var selected = selectedEntry(); return selected != null && selected.path().equals(root()); }
    boolean selectedDirectory() { var selected = selectedEntry(); return selected != null && selected.kind() == FileTreeModel.Kind.DIRECTORY; }
    List<Content> order() { return palettes.active(mode()).stream().map(palette -> palette.id.slot).toList(); }
    boolean expanded(Content id) { return palette(id).expanded; }
    boolean hintsVisible(Content id) { return palette(id).hints; }
    void hintsVisible(Content id, boolean value) {
        palette(id).hints = value;
        if (id == Content.SEARCH) {
            if (notesMode) notesSearch.hintsVisible = value;
            else search.hintsVisible = value;
        }
    }
    private int height(Content id) { return palette(id).height; }
    private void height(Content id, int value) {
        int bounded = Math.max(1, Math.min(10_000, value));
        palette(id).height = bounded;
    }
    private void expanded(Content id, boolean value) { palette(id).expanded = value; }

    PalettePreferences preferences() {
        ModeLayout layout = notesMode ? layouts.get(PaletteModel.Mode.FILES) : captureLayout();
        var files = palettes.palette(PaletteModel.Id.FILES); var find = palettes.palette(PaletteModel.Id.FILE_SEARCH);
        return new PalettePreferences(layout.width(), files.height, find.height, files.expanded, find.expanded,
            palettes.active(PaletteModel.Mode.FILES).getFirst().id == PaletteModel.Id.FILE_SEARCH,
            layout.maximized() == null ? PalettePreferences.Maximized.NONE : layout.maximized() == Content.FOLDERS
                ? PalettePreferences.Maximized.FILES : PalettePreferences.Maximized.SEARCH, layout.visible(), files.hints, find.hints);
    }
    void defaults(PalettePreferences value) {
        var files = palettes.palette(PaletteModel.Id.FILES); var find = palettes.palette(PaletteModel.Id.FILE_SEARCH);
        files.height = value.filesHeight(); find.height = value.searchHeight(); files.expanded = value.filesExpanded(); find.expanded = value.searchExpanded();
        files.hints = value.filesHints(); find.hints = value.searchHints(); search.hintsVisible = value.searchHints();
        palettes.position(PaletteModel.Mode.FILES, Content.SEARCH, Content.FOLDERS, value.searchFirst());
        Content maximized = switch (value.maximized()) { case NONE -> null; case FILES -> Content.FOLDERS; case SEARCH -> Content.SEARCH; };
        ModeLayout previous = notesMode ? layouts.get(PaletteModel.Mode.FILES) : captureLayout();
        ModeLayout layout = new ModeLayout(value.width(), maximized == null ? previous.content() : maximized,
            maximized, value.visible(), previous.headerFocused());
        if (notesMode) layouts.put(PaletteModel.Mode.FILES, layout); else applyLayout(layout);
    }
    void activate(Content id) {
        closeMenus(); content = id; expanded(id, true);
        if (maximized != null && maximized != id) maximized = null;
        visible = true; focused = true; headerFocused = false;
        if (id == Content.SEARCH) {
            if (notesMode) notesSearch.requestedFocus = NotesSearchPanel.Target.QUERY;
            else search.requestedFocus = ProjectSearchPanel.Target.QUERY;
        }
    }
    void closeMenus() {
        search.dismissPopups();
        notes.closeMenu(); notesSearch.dismissPopups();
        for (var palette : palettes.active(mode())) if (palette.header.menuOpen()) palette.header = ToolPalette.State.initial();
    }
    boolean tick(long now) {
        if (!visible || !focused || placement == null) return false;
        boolean changed = false;
        for (var palette : palettes.active(mode())) {
            var action = palette.header.tick(now);
            if (action.isPresent()) { adopt(palette.id.slot, action.orElseThrow()); changed = true; }
        }
        return changed;
    }
    long nanosUntilWakeup(long now) {
        if (!visible || !focused || placement == null) return -1L;
        long next = -1L;
        for (var palette : palettes.active(mode())) {
            long delay = palette.header.nanosUntilWakeup(now);
            if (delay >= 0L && (next < 0L || delay < next)) next = delay;
        }
        return next;
    }
    void open() {
        Path root = java.util.Objects.requireNonNull(project.root(), "Open a project before attaching its Files palette");
        if (tree != null) tree.close();
        tree = Explorer.sidebar(root, fileOperations.get());
        tree.setShowHiddenFiles(showHiddenFiles);
        tree.setShowCompactSizes(showCompactSizes);
        content = maximized != null ? maximized : Content.FOLDERS;
        headerFocused = maximized == null && !expanded(content); visible = true; focused = true;
        splitterState = Splitter.State.initial(); heightState = Splitter.State.initial();
        closeMenus(); placement = null; capturePlacement = null;
    }
    SplitPane prepareLayout(Rect body) {
        if (!visible) { focused = false; closeMenus(); return null; }
        var split = SplitPane.sideBySide(body, preferredWidth, 16, 24);
        if (!split.divided()) { focused = false; closeMenus(); }
        return split;
    }
    Placement place(SplitPane split, Rect clip, boolean interactive) {
        if (split == null || !split.divided()) { placement = null; return null; }
        if (!focused || !interactive) closeMenus();
        Rect left = split.firstBounds();
        if (notesMode) notesSearch.hintsVisible = hintsVisible(Content.SEARCH);
        var items = palettes.active(mode()).stream().map(palette -> new PaletteDock.Item<>(palette.id.slot,
            palette.expanded, palette.height, palette.id.slot == Content.FOLDERS ? 3
                : notesMode ? NotesSearchPanel.minimumHeight(notesSearch, left.width())
                    : ProjectSearchView.minimumHeight(search, left.width()))).toList();
        var dock = PaletteDock.layout(left, items, content, maximized);
        var files = dock.slot(Content.FOLDERS);
        var find = dock.slot(Content.SEARCH);
        var filesBody = ToolPalette.bodyLayout(files == null ? new Rect(left.x(), left.y(), 0, 0) : files.body(), hintsVisible(Content.FOLDERS), 1);
        // Overlays take input ownership without disabling the visible palette contents.
        var placedTree = notesMode || files == null || files.body().isEmpty() || tree == null ? null
            : tree.place(filesBody.contentBounds(), clip, focused && content == Content.FOLDERS && !headerFocused && interactive, true);
        var notesView = !notesMode || files == null || files.body().isEmpty() ? null
            : notes.place(filesBody.contentBounds(), focused && content == Content.FOLDERS && !headerFocused && interactive, true);
        var searchView = notesMode || find == null || find.body().isEmpty() ? null
            : search.place(find.body(), focused && content == Content.SEARCH && !headerFocused && interactive, true, root());
        var notesSearchBody = ToolPalette.bodyLayout(find == null ? new Rect(left.x(), left.y(), 0, 0) : find.body(), false, 0);
        var notesSearchView = !notesMode || find == null || find.body().isEmpty() ? null
            : notesSearch.place(find.body(), focused && content == Content.SEARCH && !headerFocused && interactive, true);
        if (focused && !headerFocused && (content == Content.FOLDERS
            ? notesMode ? notesView == null : placedTree == null && tree != null
            : notesMode ? notesSearchView == null : searchView == null)) headerFocused = true;
        ArrayList<Header> placedHeaders = new ArrayList<>();
        var menuViewport = new Rect(clip.x(), left.y(), clip.width(), left.height()).intersection(clip);
        for (var slot : dock.slots()) {
            var id = slot.id();
            HashSet<ToolPalette.Action> disabled = new HashSet<>();
            if (order().getFirst() == id) disabled.add(ToolPalette.Action.MOVE_UP);
            else disabled.add(ToolPalette.Action.MOVE_DOWN);
            if (dock.dividers().isEmpty()) { disabled.add(ToolPalette.Action.TALLER); disabled.add(ToolPalette.Action.SHORTER); }
            String title = palette(id).id.title;
            if (id == Content.SEARCH && slot.body().isEmpty()) title = ProjectSearchPresentation.collapsedTitle(notesMode ? notesSearch : search);
            if (expanded(id) && slot.body().isEmpty()) title += " · compact";
            var view = new ToolPalette(title, expanded(id) || maximized == id, maximized == id, hintsVisible(id), palette(id).header, disabled, reorderable).layout(slot.bounds(), menuViewport);
            var scope = FocusScope.single(id, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("header", view, FocusSpace.root(left), true, interactive && !view.bounds().isEmpty()));
            placedHeaders.add(new Header(id, view, scope));
        }
        ArrayList<HeightDivider> dividers = new ArrayList<>();
        for (var divider : dock.dividers()) dividers.add(new HeightDivider(divider.before(), divider.after(),
            new Splitter(divider.split(), heightState).layout(), divider.split()));
        placement = new Placement(left, split.secondBounds(), placedTree, new Splitter(split, splitterState).layout(),
            root(), focused && interactive, List.copyOf(placedHeaders), searchView, dock, List.copyOf(dividers),
            headerFocused, content, insertionRow, filesBody, filesHint(left.width()), notesView, notesSearchView, notesSearchBody);
        capturePlacement = placement;
        return placement;
    }
    private String filesHint(int width) {
        if (notesMode) return width >= 34 ? "↑↓ Notes · ←→ Groups · Enter Open" : "↑↓ Move · Enter Open";
        String enter = selectedDirectory() ? "Toggle" : "Open";
        var hints = List.of("↑↓ Navigate · ←→ Folders · Enter " + enter + " · Esc Editor",
            "↑↓ Move · Enter " + enter + " · Esc Editor", "↑↓ Move · Enter " + enter);
        return hints.stream().filter(text -> CellText.width(text) <= width).findFirst().orElse("Enter " + enter);
    }
    void resize(Splitter.StateChanged changed) { preferredWidth = Math.min(10_000, changed.firstExtent()); splitterState = changed.state(); }
    void resizeHeight(HeightDivider divider, Splitter.StateChanged changed) {
        height(divider.before(), changed.firstExtent() - 1);
        height(divider.after(), divider.split().bounds().height() - changed.firstExtent() - 2);
        heightState = changed.state();
    }
    void adopt(Content id, ToolPalette.Change change) {
        if (!reorderable && (change.action() == ToolPalette.Action.DRAG || change.action() == ToolPalette.Action.DROP
            || change.action() == ToolPalette.Action.MOVE_UP || change.action() == ToolPalette.Action.MOVE_DOWN)) {
            palette(id).header = change.state().idle();
            insertionRow = -1;
            return;
        }
        palette(id).header = change.state();
        if (change.action() == ToolPalette.Action.DRAG || !change.state().dragging()) insertionRow = -1;
        switch (change.action()) {
            case TOGGLE -> {
                if (maximized == id) { expanded(id, false); maximized = null; }
                else expanded(id, !expanded(id));
            }
            case MAXIMIZE -> maximized = maximized == id ? null : id;
            case TOGGLE_HINTS -> {
                hintsVisible(id, !hintsVisible(id));
            }
            case MOVE_UP -> palettes.move(mode(), id, -1);
            case MOVE_DOWN -> palettes.move(mode(), id, 1);
            case WIDER -> preferredWidth = Math.min(10_000, preferredWidth + 2);
            case NARROWER -> preferredWidth = Math.max(16, preferredWidth - 2);
            case TALLER, SHORTER -> {
                if (placement != null && !placement.heights().isEmpty()) {
                    var divider = placement.heights().getFirst();
                    int delta = (change.action() == ToolPalette.Action.TALLER ? 2 : -2) * (divider.before() == id ? 1 : -1);
                    int extent = divider.split().clampFirstExtent((long) divider.split().firstExtent() + delta);
                    resizeHeight(divider, new Splitter.StateChanged(extent, Splitter.State.initial()));
                }
            }
            case DRAG, DROP -> {
                if (placement == null || !placement.bounds().contains(change.column(), change.row())) break;
                for (var slot : placement.dock().slots()) if (slot.id() != id) {
                    boolean before = change.row() < slot.bounds().y() + Math.max(1, slot.bounds().height() / 2);
                    int marker = before ? slot.bounds().y() : Math.max(slot.bounds().y(), slot.bounds().bottomExclusive() - 1);
                    if (change.action() == ToolPalette.Action.DRAG) insertionRow = marker;
                    else palettes.position(mode(), id, slot.id(), before);
                }
            }
            default -> { }
        }
    }
    @Override public void close() {
        if (tree != null) tree.close(); tree = null;
        // Layout preferences survive disposal so normal-exit settings capture can persist them.
        focused = false; placement = null; capturePlacement = null;
        splitterState = Splitter.State.initial(); heightState = Splitter.State.initial(); insertionRow = -1;
        closeMenus();
        for (var mode : PaletteModel.Mode.values()) for (var palette : palettes.active(mode)) palette.header = ToolPalette.State.initial();
    }
    record Header(Content id, ToolPalette.Placement view, FocusScope<String, ToolPalette.Change> scope) {}
    record HeightDivider(Content before, Content after, Splitter.Placement view, SplitPane split) {
        FocusScope<String, Splitter.StateChanged> scope() {
            return FocusScope.single(HEIGHT_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("height", view, FocusSpace.root(split.bounds()), false, true));
        }
    }
    record Placement(Rect bounds, Rect documentBounds, FileTreeView.Placement tree,
                     Splitter.Placement divider, Path root, boolean focused, List<Header> headers,
                     ProjectSearchView.Placement search, PaletteDock.Layout<Content> dock,
                     List<HeightDivider> heights, boolean headerFocused, Content content, int insertionRow,
                     ToolPalette.BodyLayout filesBody, String filesHint, NotesPanel.Placement notes,
                     NotesSearchPanel.Placement notesSearch, ToolPalette.BodyLayout notesSearchBody) {
        Header header(Content id) { return headers.stream().filter(header -> header.id() == id).findFirst().orElse(null); }
        Header menu() { return headers.stream().filter(header -> header.view().menuOpen()).findFirst().orElse(null); }
        FocusScope<String, FileTreeView.Action> treeScope() {
            return FocusScope.single(TREE_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("tree", tree.captureTarget(), FocusSpace.root(bounds), false, tree.enabled()));
        }
        FocusScope<String, NotesPanel.Action> notesScope() {
            return FocusScope.single(NOTES_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("notes", notes.captureTarget(), FocusSpace.root(bounds), false, notes.enabled()));
        }
        FocusScope<String, Splitter.StateChanged> dividerScope() {
            return FocusScope.single(DIVIDER_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("divider", divider, FocusSpace.root(divider.bounds()), false, true));
        }
        void paint(Canvas canvas, Theme theme) {
            var body = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            canvas.fill(bounds, body);
            if (tree != null) tree.paint(canvas, theme);
            else if (notes != null) notes.paint(canvas, theme, new WidgetState(focused && !headerFocused && content == Content.FOLDERS, true));
            else {
                var files = dock.slot(Content.FOLDERS);
                if (files != null && !files.body().isEmpty()) CellText.drawClipped(canvas, files.body().x(), files.body().y(), " Open folder...", body, files.body().width());
            }
            filesBody.paintHint(canvas, theme, filesHint);
            if (search != null) search.paint(canvas, theme);
            if (notesSearch != null) {
                notesSearch.paint(canvas, theme);
            }
            for (var height : heights) height.view().paint(canvas, theme, new WidgetState(false, true));
            for (var header : headers) header.view().paint(canvas, theme,
                new WidgetState(focused && headerFocused && content == header.id(), true));
            if (insertionRow >= bounds.y() && insertionRow < bounds.bottomExclusive())
                CellText.drawClipped(canvas, bounds.x(), insertionRow, "━".repeat(bounds.width()),
                    theme.resolveStyle(WidgetThemeKeys.PALETTE_INSERTION, theme.resolveStyle(WidgetThemeKeys.BUTTON_FOCUSED, body)), bounds.width());
            divider.paint(canvas, theme, new WidgetState(focused, true));
        }
        void paintMenus(Canvas canvas, Theme theme) {
            for (var header : headers) header.view().paintMenu(canvas, theme);
        }
    }
}
