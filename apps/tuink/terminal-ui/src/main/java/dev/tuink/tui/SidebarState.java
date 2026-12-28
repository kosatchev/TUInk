package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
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
    enum Content { FOLDERS, SEARCH, NOTES, NOTE_SEARCH, GIT, GIT_BRANCHES, HISTORY }
    private static final Object TREE_SCOPE = new Object(), NOTES_SCOPE = new Object(), GIT_SCOPE = new Object(), BRANCHES_SCOPE = new Object(), HISTORY_SCOPE = new Object(), DIVIDER_SCOPE = new Object();
    private static final java.util.Map<Content, Object> HEIGHT_SCOPES = java.util.Map.of(
        Content.FOLDERS, new Object(), Content.SEARCH, new Object(), Content.NOTES, new Object(), Content.NOTE_SEARCH, new Object(),
        Content.GIT, new Object(), Content.GIT_BRANCHES, new Object(), Content.HISTORY, new Object());
    private final ProjectContext project;
    private final java.util.function.Supplier<dev.tuiframe.explorer.file.ExplorerOperations> fileOperations;
    final ProjectSearchPanel search = new ProjectSearchPanel();
    final NotesPanel notes = new NotesPanel();
    final NotesSearchPanel notesSearch = new NotesSearchPanel();
    final GitPanel git = new GitPanel();
    final GitBranchesPanel branches = new GitBranchesPanel();
    final FileHistoryPanel history = new FileHistoryPanel();
    final GitTreeDecorations gitTree = new GitTreeDecorations();
    private final PaletteModel palettes = new PaletteModel();
    private boolean notesMode;
    private boolean reorderable = true;
    private boolean showHiddenFiles;
    private boolean showCompactSizes;
    private PalettePreferences.Layout layout = PalettePreferences.Layout.CUSTOM;
    private Content singlePalette = Content.FOLDERS;
    Content content = Content.FOLDERS, maximized;
    boolean headerFocused;
    Explorer tree;
    Explorer virtualTree;
    java.util.Set<Path> virtualFiles = java.util.Set.of();
    boolean visible, focused, mutating;
    int preferredWidth = 30;
    int insertionRow = -1;
    Splitter.State splitterState = Splitter.State.initial();
    final EnumMap<Content, Splitter.State> heightStates = new EnumMap<>(Content.class);
    Placement placement, capturePlacement;

    SidebarState(ProjectContext project,
        java.util.function.Supplier<dev.tuiframe.explorer.file.ExplorerOperations> fileOperations) {
        this.project = java.util.Objects.requireNonNull(project);
        this.fileOperations = java.util.Objects.requireNonNull(fileOperations);
    }
    private PaletteModel.Palette palette(Content id) { return palettes.palette(id); }
    private List<PaletteModel.Palette> activePalettes() {
        palettes.files(project.root() != null);
        return palettes.active();
    }
    boolean available(Content id) { return id != null && order().contains(id); }
    boolean hasPalettes() { return !order().isEmpty(); }
    boolean notesFocused() { return content == Content.NOTES || content == Content.NOTE_SEARCH; }
    boolean notesMode() { return notesMode; }
    boolean gitEnabled() { return palettes.gitEnabled(); }
    boolean gitStatusVisible() {
        if (!visible || !gitEnabled()) return false;
        if (available(maximized)) return maximized == Content.GIT || maximized == Content.GIT_BRANCHES || maximized == Content.FOLDERS;
        return expanded(Content.GIT) || expanded(Content.GIT_BRANCHES) || expanded(Content.FOLDERS);
    }
    void enableGit() { gitAvailable(true); }
    void gitAvailable(boolean available) {
        if (available == gitEnabled()) return;
        palettes.git(available);
        reconcilePalettes();
    }
    private void reconcilePalettes() {
        var active = order();
        if (available(maximized)) content = maximized;
        else if (layout == PalettePreferences.Layout.SINGLE && !headerFocused && !expanded(content)
            && expanded(singlePalette())) content = singlePalette();
        if (!active.contains(content)) {
            content = active.contains(maximized) ? maximized : active.stream().filter(this::expanded).findFirst()
                .orElse(active.isEmpty() ? Content.FOLDERS : active.getFirst());
            headerFocused = false; focused = false;
            placement = null;
        }
    }
    void enableHistory() { historyAvailable(true); }
    void historyAvailable(boolean available) {
        if (palettes.historyEnabled() == available) return;
        palettes.history(available); reconcilePalettes();
    }
    boolean historyEnabled() { return palettes.historyEnabled(); }
    boolean historyVisible() {
        return visible && historyEnabled() && (!available(maximized) ? expanded(Content.HISTORY) : maximized == Content.HISTORY);
    }
    Content adjacent(Content from, int direction) {
        var order = order(); return order.isEmpty() ? from : order.get(Math.floorMod(order.indexOf(from) + direction, order.size()));
    }
    void reorderable(boolean enabled) {
        if (reorderable == enabled) return;
        reorderable = enabled;
        insertionRow = -1;
        for (var palette : activePalettes()) palette.header = palette.header.idle();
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
        closeMenus(); notesMode = enabled; palettes.notes(enabled);
        reconcilePalettes(); capturePlacement = null; insertionRow = -1;
        heightStates.clear();
    }
    void notesAutomatic(boolean expanded) {
        if (!palette(Content.NOTES).expansionSpecified) palette(Content.NOTES).expanded = expanded;
    }
    void suggestNotesOverview() {
        if (!available(Content.NOTES) || !expanded(Content.NOTES) || available(maximized)) return;
        closeMenus(); content = Content.NOTES; headerFocused = false;
    }
    Path root() { return project.root(); }
    boolean canUndo() { return !notesFocused() && tree != null && !mutating && tree.operations().canUndo(); }
    boolean canRedo() { return !notesFocused() && tree != null && !mutating && tree.operations().canRedo(); }
    String undoLabel() { return tree == null ? "Undo" : tree.operations().undoLabel(); }
    String redoLabel() { return tree == null ? "Redo" : tree.operations().redoLabel(); }
    FileTreeModel.Entry selectedEntry() { return notesFocused() || tree == null ? null : tree.selectedEntry(); }
    boolean selectedRoot() { var selected = selectedEntry(); return selected != null && selected.path().equals(root()); }
    boolean selectedDirectory() { var selected = selectedEntry(); return selected != null && selected.kind() == FileTreeModel.Kind.DIRECTORY; }
    List<Content> order() { return activePalettes().stream().map(palette -> palette.id.slot).toList(); }
    PalettePreferences.Layout layout() { return layout; }
    void layout(PalettePreferences.Layout value) {
        java.util.Objects.requireNonNull(value);
        if (value == PalettePreferences.Layout.SINGLE && layout != value) {
            singlePalette = available(content) && palette(content).expanded ? content : activePalettes().stream()
                .filter(p -> p.expanded).map(p -> p.id.slot).findFirst().orElse(content);
            content = singlePalette;
        }
        layout = value; maximized = null;
        closeMenus(); heightStates.clear(); placement = capturePlacement = null; insertionRow = -1;
    }
    private Content singlePalette() {
        if (available(singlePalette)) return singlePalette;
        return activePalettes().stream().filter(p -> p.expanded).map(p -> p.id.slot).findFirst().orElse(singlePalette);
    }
    boolean expanded(Content id) {
        return palette(id).expanded && (layout != PalettePreferences.Layout.SINGLE || id == singlePalette());
    }
    boolean hintsVisible(Content id) { return palette(id).hints; }
    void hintsVisible(Content id, boolean value) {
        palette(id).hints = value;
        if (id == Content.SEARCH) search.hintsVisible = value;
        if (id == Content.NOTE_SEARCH) notesSearch.hintsVisible = value;
    }
    private int height(Content id) { return palette(id).height; }
    private void height(Content id, int value) {
        int bounded = Math.max(1, Math.min(10_000, value));
        palette(id).height = bounded;
    }
    private void expanded(Content id, boolean value) {
        palette(id).expanded = value; palette(id).expansionSpecified = true;
        if (value && layout == PalettePreferences.Layout.SINGLE) singlePalette = id;
    }

    PalettePreferences preferences() {
        var files = palettes.palette(PaletteModel.Id.FILES); var find = palettes.palette(PaletteModel.Id.FILE_SEARCH);
        var order = palettes.order();
        var contextual = java.util.Arrays.stream(PaletteModel.Id.values()).filter(id -> id != PaletteModel.Id.FILES && id != PaletteModel.Id.FILE_SEARCH).map(id -> {
            var p = palettes.palette(id);
            return new PalettePreferences.ContextPalette(PalettePreferences.Id.valueOf(id.name()), p.height,
                id == PaletteModel.Id.NOTES && !p.expansionSpecified ? true : p.expanded, p.hints, p.expansionSpecified);
        }).toList();
        return new PalettePreferences(preferredWidth, files.height, find.height, files.expanded, find.expanded,
            order.indexOf(PaletteModel.Id.FILE_SEARCH) < order.indexOf(PaletteModel.Id.FILES),
            maximized == null ? PalettePreferences.Maximized.NONE : maximized == Content.FOLDERS ? PalettePreferences.Maximized.FILES
                : maximized == Content.SEARCH ? PalettePreferences.Maximized.SEARCH : PalettePreferences.Maximized.valueOf(maximized.name()),
            visible, files.hints, find.hints, contextual, order.stream().map(id -> PalettePreferences.Id.valueOf(id.name())).toList(),
            layout, PalettePreferences.Id.valueOf(palette(singlePalette).id.name()));
    }
    void defaults(PalettePreferences value) {
        var files = palettes.palette(PaletteModel.Id.FILES); var find = palettes.palette(PaletteModel.Id.FILE_SEARCH);
        files.height = value.filesHeight(); find.height = value.searchHeight(); files.expanded = value.filesExpanded(); find.expanded = value.searchExpanded();
        files.hints = value.filesHints(); find.hints = value.searchHints(); search.hintsVisible = value.searchHints();
        for (var saved : value.contextual()) {
            var p = palettes.palette(PaletteModel.Id.valueOf(saved.id().name()));
            p.height = saved.height(); p.expanded = saved.expanded(); p.hints = saved.hints(); p.expansionSpecified = saved.expansionSpecified();
        }
        palettes.order(value.order());
        layout = value.layout(); singlePalette = palettes.palette(PaletteModel.Id.valueOf(value.singlePalette().name())).id.slot;
        preferredWidth = value.width(); visible = value.visible();
        maximized = switch (value.maximized()) { case NONE -> null; case FILES -> Content.FOLDERS; case SEARCH -> Content.SEARCH;
            default -> Content.valueOf(value.maximized().name()); };
        if (maximized != null) content = maximized;
        else if (layout == PalettePreferences.Layout.SINGLE) content = singlePalette();
        reconcilePalettes();
    }
    void activate(Content id) {
        if (!available(id)) return;
        closeMenus(); content = id; expanded(id, true);
        if (maximized != null && maximized != id) maximized = null;
        visible = true; focused = true; headerFocused = false;
        if (id == Content.SEARCH) {
            search.requestedFocus = ProjectSearchPanel.Target.QUERY;
        }
        if (id == Content.NOTE_SEARCH) notesSearch.requestedFocus = NotesSearchPanel.Target.QUERY;
    }
    void closeMenus() {
        history.dismissPopups(); branches.dismissPopup();
        search.dismissPopups();
        notes.closeMenu(); notesSearch.dismissPopups();
        for (var id : PaletteModel.Id.values()) if (palettes.palette(id).header.menuOpen()) palettes.palette(id).header = ToolPalette.State.initial();
    }
    boolean tick(long now) {
        if (!visible || !focused || placement == null) return false;
        boolean changed = false;
        for (var palette : activePalettes()) {
            var action = palette.header.tick(now);
            if (action.isPresent()) { adopt(palette.id.slot, action.orElseThrow()); changed = true; }
        }
        return changed;
    }
    long nanosUntilWakeup(long now) {
        if (!visible || !focused || placement == null) return -1L;
        long next = -1L;
        for (var palette : activePalettes()) {
            long delay = palette.header.nanosUntilWakeup(now);
            if (delay >= 0L && (next < 0L || delay < next)) next = delay;
        }
        return next;
    }
    void open() { open(true); }

    void open(boolean autoRefresh) {
        Path root = java.util.Objects.requireNonNull(project.root(), "Open a project before attaching its Files palette");
        if (tree != null) tree.close();
        gitTree.clear(); virtualTree = null; virtualFiles = java.util.Set.of();
        tree = Explorer.sidebar(root, fileOperations.get(), new FileTreeModel.ListingOptions(showHiddenFiles, autoRefresh));
        tree.setShowCompactSizes(showCompactSizes);
        content = maximized == Content.FOLDERS || maximized == Content.SEARCH ? maximized
            : layout == PalettePreferences.Layout.SINGLE ? singlePalette() : Content.FOLDERS;
        headerFocused = maximized == null && !expanded(content); visible = true; focused = true;
        splitterState = Splitter.State.initial(); heightStates.clear();
        closeMenus(); placement = null; capturePlacement = null;
    }
    SplitPane prepareLayout(Rect body) {
        reconcilePalettes();
        if (!visible || !hasPalettes()) { focused = false; closeMenus(); return null; }
        var split = SplitPane.sideBySide(body, preferredWidth, 16, 24);
        if (!split.divided()) { focused = false; closeMenus(); }
        return split;
    }
    Placement place(SplitPane split, Rect clip, boolean interactive) {
        if (split == null || !split.divided()) { placement = null; return null; }
        if (!focused || !interactive) closeMenus();
        Rect left = split.firstBounds();
        notesSearch.hintsVisible = hintsVisible(Content.NOTE_SEARCH);
        var active = activePalettes();
        int equalMinimum = active.stream().filter(p -> expanded(p.id.slot))
            .mapToInt(p -> minimumHeight(p.id.slot, left.width())).max().orElse(3);
        var items = active.stream().map(palette -> new PaletteDock.Item<>(palette.id.slot,
            expanded(palette.id.slot), layout == PalettePreferences.Layout.EQUAL ? 1 : palette.height,
            layout == PalettePreferences.Layout.EQUAL ? equalMinimum : minimumHeight(palette.id.slot, left.width()))).toList();
        var dock = PaletteDock.layout(left, items, content, available(maximized) ? maximized : null);
        var files = dock.slot(Content.FOLDERS); var find = dock.slot(Content.SEARCH);
        var notesSlot = dock.slot(Content.NOTES); var notesFind = dock.slot(Content.NOTE_SEARCH);
        var gitSlot = dock.slot(Content.GIT); var branchSlot = dock.slot(Content.GIT_BRANCHES); var historySlot = dock.slot(Content.HISTORY);
        var empty = new Rect(left.x(), left.y(), 0, 0);
        var filesBody = ToolPalette.bodyLayout(files == null ? empty : files.body(), hintsVisible(Content.FOLDERS), 1);
        var notesBody = ToolPalette.bodyLayout(notesSlot == null ? empty : notesSlot.body(), hintsVisible(Content.NOTES), 1);
        var gitBody = ToolPalette.bodyLayout(gitSlot == null ? empty : gitSlot.body(), hintsVisible(Content.GIT), 1);
        var branchBody = ToolPalette.bodyLayout(branchSlot == null ? empty : branchSlot.body(), hintsVisible(Content.GIT_BRANCHES), 1);
        var historyBody = ToolPalette.bodyLayout(historySlot == null ? empty : historySlot.body(), hintsVisible(Content.HISTORY), 1);
        var notesSearchBody = ToolPalette.bodyLayout(notesFind == null ? empty : notesFind.body(), false, 0);
        var placedTree = filesBody.contentBounds().isEmpty() || tree == null ? null
            : tree.place(filesBody.contentBounds(), clip, focused && content == Content.FOLDERS && !headerFocused && interactive, true);
        var notesView = notesBody.contentBounds().isEmpty() ? null
            : notes.place(notesBody.contentBounds(), focused && content == Content.NOTES && !headerFocused && interactive, true);
        var searchView = find == null || find.body().isEmpty() ? null
            : search.place(find.body(), focused && content == Content.SEARCH && !headerFocused && interactive, true, root());
        var notesSearchView = notesFind == null || notesFind.body().isEmpty() ? null
            : notesSearch.place(notesFind.body(), focused && content == Content.NOTE_SEARCH && !headerFocused && interactive, true);
        var gitView = gitBody.contentBounds().isEmpty() ? null
            : git.place(gitBody.contentBounds(), focused && content == Content.GIT && !headerFocused && interactive, true);
        var branchView = branchBody.contentBounds().isEmpty() ? null
            : branches.place(branchBody.contentBounds(), left.intersection(clip), focused && content == Content.GIT_BRANCHES && !headerFocused && interactive, true);
        var historyView = historyBody.contentBounds().isEmpty() ? null
            : history.place(historyBody.contentBounds(), left.intersection(clip), focused && content == Content.HISTORY && !headerFocused && interactive, true);
        if (focused && !headerFocused && switch (content) {
            case FOLDERS -> placedTree == null && tree != null;
            case SEARCH -> searchView == null;
            case NOTES -> notesView == null;
            case NOTE_SEARCH -> notesSearchView == null;
            case GIT -> gitView == null;
            case GIT_BRANCHES -> branchView == null;
            case HISTORY -> historyView == null;
        }) headerFocused = true;
        ArrayList<Header> placedHeaders = new ArrayList<>();
        var menuViewport = new Rect(clip.x(), left.y(), clip.width(), left.height()).intersection(clip);
        for (var slot : dock.slots()) {
            var id = slot.id();
            HashSet<ToolPalette.Action> disabled = new HashSet<>();
            if (order().getFirst() == id) disabled.add(ToolPalette.Action.MOVE_UP);
            if (order().getLast() == id) disabled.add(ToolPalette.Action.MOVE_DOWN);
            if (layout != PalettePreferences.Layout.CUSTOM || dock.dividers().stream().noneMatch(value -> value.before() == id || value.after() == id)) {
                disabled.add(ToolPalette.Action.TALLER); disabled.add(ToolPalette.Action.SHORTER);
            }
            String title = palette(id).id.title;
            if (id == Content.FOLDERS) title += gitTree.header();
            if (id == Content.SEARCH && slot.body().isEmpty()) title = "File " + ProjectSearchPresentation.collapsedTitle(search);
            if (expanded(id) && slot.body().isEmpty()) title += UiSymbols.label(" · compact");
            var view = new ToolPalette(title, expanded(id) || maximized == id, maximized == id, hintsVisible(id), palette(id).header, disabled, reorderable).layout(slot.bounds(), menuViewport);
            var scope = FocusScope.single(id, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("header", view, FocusSpace.root(left), true, interactive && !view.bounds().isEmpty()));
            placedHeaders.add(new Header(id, view, scope));
        }
        ArrayList<HeightDivider> dividers = new ArrayList<>();
        if (layout == PalettePreferences.Layout.CUSTOM) for (var divider : dock.dividers()) dividers.add(new HeightDivider(divider.before(), divider.after(),
            new Splitter(divider.split(), heightStates.getOrDefault(divider.before(), Splitter.State.initial())).layout(), divider.split()));
        placement = new Placement(left, split.secondBounds(), placedTree, new Splitter(split, splitterState).layout(),
            root(), focused && interactive, List.copyOf(placedHeaders), searchView, dock, List.copyOf(dividers),
            headerFocused, content, insertionRow, filesBody, filesHint(left.width()), notesView, notesBody, notesSearchView,
            notesSearchBody, gitView, gitBody, branchView, branchBody, historyView, historyBody);
        capturePlacement = placement;
        return placement;
    }
    private String filesHint(int width) {
        if (!gitTree.notice().isEmpty()) return gitTree.notice();
        String enter = selectedDirectory() ? "Toggle" : "Open";
        var hints = List.of(UiSymbols.label("↑↓ Navigate · ←→ Folders · Enter ") + enter + UiSymbols.label(" · Esc Editor"),
            UiSymbols.label("↑↓ Move · Enter ") + enter + UiSymbols.label(" · Esc Editor"), UiSymbols.label("↑↓ Move · Enter ") + enter);
        return hints.stream().filter(text -> CellText.width(text) <= width).findFirst().orElse("Enter " + enter);
    }
    private int minimumHeight(Content id, int width) {
        return switch (id) {
            case HISTORY -> 5;
            case SEARCH -> ProjectSearchView.minimumHeight(search, width);
            case NOTE_SEARCH -> NotesSearchPanel.minimumHeight(notesSearch, width);
            default -> 3;
        };
    }
    void resize(Splitter.StateChanged changed) { preferredWidth = Math.min(10_000, changed.firstExtent()); splitterState = changed.state(); }
    void resizeHeight(HeightDivider divider, Splitter.StateChanged changed) {
        if (layout != PalettePreferences.Layout.CUSTOM || placement == null) return;
        heightStates.put(divider.before(), changed.state());
        int extent = divider.split().clampFirstExtent(changed.firstExtent());
        if (extent == divider.split().firstExtent()) return;
        // Basis points retain proportions across terminal sizes and leave hidden palettes' shares intact.
        var ids = PaletteModel.Id.values();
        long remainingWeight = java.util.Arrays.stream(ids).mapToLong(id -> palettes.palette(id).height).sum();
        int remaining = 10_000;
        for (int i = 0; i < ids.length; i++) {
            var p = palettes.palette(ids[i]); int old = p.height;
            int share = (int) Math.ceilDiv((long) remaining * old, remainingWeight);
            p.height = Math.max(1, Math.min(remaining - (ids.length - i - 1), share));
            remaining -= p.height; remainingWeight -= old;
        }
        var slots = placement.dock().slots().stream().filter(slot -> !slot.body().isEmpty()).toList();
        remaining = slots.stream().mapToInt(slot -> height(slot.id())).sum();
        int[] wantedRows = new int[slots.size()];
        long rows = 0;
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            wantedRows[i] = slot.id() == divider.before() ? extent - 1 : slot.id() == divider.after()
                ? divider.split().bounds().height() - extent - 2 : slot.body().height();
            rows += wantedRows[i];
        }
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            int wanted = wantedRows[i];
            int share = (int) Math.ceilDiv((long) remaining * wanted, rows);
            int weight = Math.max(1, Math.min(remaining - (slots.size() - i - 1), share));
            height(slot.id(), weight); remaining -= weight; rows -= wanted;
        }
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
            case MOVE_UP -> palettes.move(id, -1);
            case MOVE_DOWN -> palettes.move(id, 1);
            case WIDER -> preferredWidth = Math.min(10_000, preferredWidth + 2);
            case NARROWER -> preferredWidth = Math.max(16, preferredWidth - 2);
            case TALLER, SHORTER -> {
                if (placement != null && !placement.heights().isEmpty()) {
                    var divider = placement.heights().stream().filter(value -> value.before() == id).findFirst()
                        .orElseGet(() -> placement.heights().stream().filter(value -> value.after() == id).findFirst().orElseThrow());
                    int delta = (change.action() == ToolPalette.Action.TALLER ? 2 : -2) * (divider.before() == id ? 1 : -1);
                    int extent = divider.split().clampFirstExtent((long) divider.split().firstExtent() + delta);
                    resizeHeight(divider, new Splitter.StateChanged(extent, Splitter.State.initial()));
                }
            }
            case DRAG, DROP -> {
                if (placement == null || !placement.bounds().contains(change.column(), change.row())) break;
                var others = placement.dock().slots().stream().filter(slot -> slot.id() != id).toList();
                if (others.isEmpty()) break;
                var anchor = others.stream().filter(slot -> change.row() < slot.bounds().y() + Math.max(1, slot.bounds().height() / 2))
                    .findFirst().orElse(others.getLast());
                boolean before = change.row() < anchor.bounds().y() + Math.max(1, anchor.bounds().height() / 2);
                int marker = before ? anchor.bounds().y() : Math.max(anchor.bounds().y(), anchor.bounds().bottomExclusive() - 1);
                if (change.action() == ToolPalette.Action.DRAG) insertionRow = marker;
                else palettes.position(id, anchor.id(), before);
            }
            default -> { }
        }
    }
    @Override public void close() {
        if (tree != null) tree.close(); tree = null;
        gitTree.clear(); virtualTree = null; virtualFiles = java.util.Set.of();
        // Layout preferences survive disposal so normal-exit settings capture can persist them.
        focused = false; placement = null; capturePlacement = null;
        splitterState = Splitter.State.initial(); heightStates.clear(); insertionRow = -1;
        closeMenus();
        for (var id : PaletteModel.Id.values()) palettes.palette(id).header = ToolPalette.State.initial();
    }
    record Header(Content id, ToolPalette.Placement view, FocusScope<String, ToolPalette.Change> scope) {}
    record HeightDivider(Content before, Content after, Splitter.Placement view, SplitPane split) {
        FocusScope<String, Splitter.StateChanged> scope() {
            return FocusScope.single(HEIGHT_SCOPES.get(before), FocusResetPolicy.CLEARED,
                new RoutedTarget<>("height", view, FocusSpace.root(split.bounds()), false, true));
        }
    }
    record Placement(Rect bounds, Rect documentBounds, FileTreeView.Placement tree,
                     Splitter.Placement divider, Path root, boolean focused, List<Header> headers,
                     ProjectSearchView.Placement search, PaletteDock.Layout<Content> dock,
                     List<HeightDivider> heights, boolean headerFocused, Content content, int insertionRow,
                     ToolPalette.BodyLayout filesBody, String filesHint, NotesPanel.Placement notes, ToolPalette.BodyLayout notesBody,
                     NotesSearchPanel.Placement notesSearch, ToolPalette.BodyLayout notesSearchBody,
                     GitPanel.Placement git, ToolPalette.BodyLayout gitBody,
                     GitBranchesPanel.Placement branches, ToolPalette.BodyLayout branchesBody,
                     FileHistoryPanel.Placement history, ToolPalette.BodyLayout historyBody) {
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
        FocusScope<String, ListView.Action> gitScope() {
            return FocusScope.single(GIT_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("git", git, FocusSpace.root(bounds), false, true));
        }
        FocusScope<String, ListView.Action> branchesScope() {
            return FocusScope.single(BRANCHES_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("branches", branches, FocusSpace.root(bounds), false, true));
        }
        FocusScope<String, ListView.Action> historyScope() {
            return FocusScope.single(HISTORY_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("history", history, FocusSpace.root(bounds), false, true));
        }
        FocusScope<String, Splitter.StateChanged> dividerScope() {
            return FocusScope.single(DIVIDER_SCOPE, FocusResetPolicy.CLEARED,
                new RoutedTarget<>("divider", divider, FocusSpace.root(divider.bounds()), false, true));
        }
        void paint(Canvas canvas, Theme theme) {
            var body = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            canvas.fill(bounds, body);
            if (tree != null) tree.paint(canvas, theme);
            else {
                var files = dock.slot(Content.FOLDERS);
                if (files != null && !files.body().isEmpty()) CellText.drawClipped(canvas, files.body().x(), files.body().y(), " Open folder...", body, files.body().width());
            }
            filesBody.paintHint(canvas, theme, filesHint);
            if (notes != null) notes.paint(canvas, theme, new WidgetState(focused && !headerFocused && content == Content.NOTES, true));
            notesBody.paintHint(canvas, theme, UiSymbols.label("↑↓ Notes · ←→ Groups · Enter Open"));
            if (search != null) search.paint(canvas, theme);
            if (notesSearch != null) {
                notesSearch.paint(canvas, theme);
            }
            if (git != null) git.paint(canvas, theme, new WidgetState(focused && !headerFocused && content == Content.GIT, true));
            gitBody.paintHint(canvas, theme, UiSymbols.label("Enter Diff · Space Stage/Unstage · Alt+R Refresh"));
            if (branches != null) branches.paint(canvas, theme, new WidgetState(focused && !headerFocused && content == Content.GIT_BRANCHES, true));
            branchesBody.paintHint(canvas, theme, UiSymbols.label("←/→ tree · Enter open · S order · C/B compare"));
            if (history != null) history.paint(canvas, theme, new WidgetState(focused && !headerFocused && content == Content.HISTORY, true));
            historyBody.paintHint(canvas, theme, UiSymbols.label("Enter Diff · M mode · A mark · B compare · R refresh · Esc Editor"));
            for (var height : heights) height.view().paint(canvas, theme, new WidgetState(false, true));
            if (heights.isEmpty()) for (var line : dock.dividers())
                new Splitter(line.split(), Splitter.State.initial()).layout().paint(canvas, theme, new WidgetState(false, true));
            for (var header : headers) header.view().paint(canvas, theme,
                new WidgetState(focused && headerFocused && content == header.id(), true));
            if (insertionRow >= bounds.y() && insertionRow < bounds.bottomExclusive())
                CellText.drawClipped(canvas, bounds.x(), insertionRow, UiSymbols.cell('━').repeat(bounds.width()),
                    theme.resolveStyle(WidgetThemeKeys.PALETTE_INSERTION, theme.resolveStyle(WidgetThemeKeys.BUTTON_FOCUSED, body)), bounds.width());
            divider.paint(canvas, theme, new WidgetState(focused, true));
        }
        void paintMenus(Canvas canvas, Theme theme) {
            if (branches != null) branches.paintPopup(canvas, theme, new WidgetState(focused && content == Content.GIT_BRANCHES, true));
            if (history != null) history.paintPopup(canvas, theme, new WidgetState(focused && content == Content.HISTORY, true));
            for (var header : headers) header.view().paintMenu(canvas, theme);
        }
    }
}
