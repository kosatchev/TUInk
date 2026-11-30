package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.text.TerminalPlainText;
import dev.tuiframe.widget.*;
import dev.tuink.notes.NoteGroups;
import dev.tuink.notes.NoteMetadata;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Window-owned Notes presentation. The host supplies observations and executes returned intents. */
final class NotesPanel {
    enum Group { ALL, FAVORITE, TAGS, TRASH }
    enum Sort { TITLE, CREATED, MODIFIED }
    enum Command { OPEN, PROPERTIES, FAVORITE, TRASH, RESTORE, DELETE, CREATE, ATTACHMENTS, REFRESH, SETTINGS,
        SORT_TITLE, SORT_CREATED, SORT_MODIFIED, REVERSE, TOGGLE_DATES }
    enum Kind { NONE, SCOPE_CHANGED, OPEN, PROPERTIES, FAVORITE, TRASH, RESTORE, DELETE, CREATE, ATTACHMENTS, REFRESH, SETTINGS }
    record Scope(Group group, String tag) {
        Scope {
            Objects.requireNonNull(group);
            tag = tag == null ? "" : tag;
            if (group != Group.TAGS && !tag.isEmpty()) throw new IllegalArgumentException("Only a tag scope has a tag path");
        }
        static Scope all() { return new Scope(Group.ALL, ""); }
    }
    record Note(Path path, String title, List<String> tags, boolean favorite, boolean deleted, boolean dirty,
                Instant created, Instant modified, Instant fileModified, String warning) {
        Note {
            path = Objects.requireNonNull(path).toAbsolutePath().normalize();
            title = Objects.requireNonNull(title);
            tags = List.copyOf(tags);
            warning = warning == null ? "" : warning;
        }
        Note(Path path, String title, List<String> tags, boolean favorite, boolean deleted, boolean dirty,
             Instant created, Instant modified, String warning) {
            this(path, title, tags, favorite, deleted, dirty, created, modified, null, warning);
        }
    }
    record Action(Kind kind, Path path, Scope scope) {
        Action { Objects.requireNonNull(kind); Objects.requireNonNull(scope); }
    }
    /** Session-local presentation preferences, independent of catalog and project lifetime. */
    record Preferences(Sort sort, boolean descending, boolean dates, Set<String> expanded,
                       Scope scope, String selectedKey, TreeView.State tree) {
        Preferences { expanded = Set.copyOf(expanded); }
    }
    record Row(String key, Scope scope, Note note) {}
    private final Set<String> expanded = new HashSet<>(Set.of("group:ALL"));
    private List<Note> notes = List.of();
    private Map<String, Note> byId = Map.of();
    private List<TreeView.Item<Row>> rows = List.of();
    private TreeView<Row> prepared;
    private TreeView.State treeState = TreeView.State.initial();
    private Scope scope = Scope.all();
    private Sort sort = Sort.MODIFIED;
    private boolean descending = true, dates, complete = true;
    private String warning = "";
    private final dev.tuiframe.input.ClickTracker<String> clicks = new dev.tuiframe.input.ClickTracker<>();
    private Note menuNote;
    private Scope menuScope;
    private List<Command> menuCommands = List.of();
    private ListView.State menuState = ListView.State.initial();
    private int menuX, menuY;

    NotesPanel() { rebuild(); }
    void update(List<Note> observations, boolean complete, String warning) {
        LinkedHashMap<Path, Note> unique = new LinkedHashMap<>();
        for (Note note : List.copyOf(observations)) unique.put(note.path(), note);
        if (notes.equals(List.copyOf(unique.values())) && this.complete == complete
            && Objects.equals(this.warning, warning == null ? "" : warning)) return;
        this.notes = List.copyOf(unique.values());
        LinkedHashMap<String, Note> indexed = new LinkedHashMap<>();
        for (Note note : notes) indexed.put(note.path().toString(), note);
        byId = Map.copyOf(indexed);
        this.complete = complete;
        this.warning = warning == null ? "" : warning;
        rebuild();
    }
    Scope scope() { return scope; }
    void selectScope(Scope selected) {
        scope = Objects.requireNonNull(selected); closeMenu();
        if (scope.group() == Group.TAGS && !scope.tag().isEmpty()) {
            expanded.add("group:TAGS");
            String[] levels = scope.tag().split("/"); String parent = "";
            for (int i = 0; i < levels.length - 1; i++) {
                parent = parent.isEmpty() ? levels[i] : parent + "/" + levels[i]; expanded.add("tag:" + parent);
            }
        }
        rebuild(scope.tag().isEmpty() ? "group:" + scope.group() : "tag:" + scope.tag());
    }
    Note selectedNote() { Row row = selected(); return row == null ? null : row.note(); }
    List<TreeView.Item<Row>> rows() { return rows; }
    boolean menuOpen() { return !menuCommands.isEmpty(); }
    void closeMenu() { menuCommands = List.of(); menuNote = null; menuScope = null; }
    Preferences preferences() {
        Row row = selected();
        return new Preferences(sort, descending, dates, expanded, scope, row == null ? null : row.key(), treeState);
    }
    void restore(Preferences value) {
        Objects.requireNonNull(value);
        sort = Objects.requireNonNull(value.sort()); descending = value.descending(); dates = value.dates();
        expanded.clear(); expanded.addAll(value.expanded()); scope = Objects.requireNonNull(value.scope());
        treeState = Objects.requireNonNull(value.tree()); closeMenu(); rebuild(value.selectedKey());
    }
    String status() {
        String status = !complete ? "Notes: incomplete scan" : "";
        if (!warning.isEmpty()) status = append(status, warning);
        Note note = selectedNote();
        if (note != null) {
            if (note.modified() == null && note.fileModified() != null)
                status = append(status, "File date: " + formatDate(note.fileModified()));
            status = append(status, note.path().toString());
            if (!note.warning().isEmpty()) status = append(status, note.warning());
        }
        return TerminalPlainText.singleLine(status);
    }
    Action command(Command command) { return command(command, selectedNote(), scope); }
    private Action command(Command command, Note target, Scope capturedScope) {
        switch (command) {
            case SORT_TITLE -> { sort = Sort.TITLE; descending = false; rebuild(); }
            case SORT_CREATED -> { sort = Sort.CREATED; descending = true; rebuild(); }
            case SORT_MODIFIED -> { sort = Sort.MODIFIED; descending = true; rebuild(); }
            case REVERSE -> { descending = !descending; rebuild(); }
            case TOGGLE_DATES -> { dates = !dates; rebuild(); }
            case REFRESH -> { return new Action(Kind.REFRESH, null, capturedScope); }
            case SETTINGS -> { return new Action(Kind.SETTINGS, null, capturedScope); }
            case CREATE -> { if (capturedScope.group() != Group.TRASH) return new Action(Kind.CREATE, null, capturedScope); }
            default -> {
                if (target == null || command == Command.DELETE && !target.deleted()
                    || command == Command.TRASH && target.deleted() || command == Command.RESTORE && !target.deleted()) return none();
                return new Action(Kind.valueOf(command.name()), target.path(), capturedScope);
            }
        }
        return none();
    }
    private Action none() { return new Action(Kind.NONE, null, scope); }
    private static String append(String left, String right) { return left.isEmpty() ? right : left + UiSymbols.label(" · ") + right; }
    private Row selected() {
        int index = treeState.selectedIndex();
        return index < 0 || index >= rows.size() ? null : rows.get(index).value();
    }
    private void rebuild() { Row row = selected(); rebuild(row == null ? null : row.key()); }
    private void rebuild(String selectedKey) {
        var groups = NoteGroups.build(notes.stream().map(note -> new NoteGroups.Note(note.path().toString(), note.title(),
            new NoteMetadata(note.title(), note.tags(), note.created(), note.modified(), note.favorite(), note.deleted(), List.of()), note.fileModified())).toList(),
            NoteGroups.Sort.valueOf(sort.name()), descending);
        List<Note> active = project(groups.members(NoteGroups.Scope.all()));
        ArrayList<TreeView.Item<Row>> next = new ArrayList<>();
        group(next, Group.ALL, "All notes", active, active.size());
        List<Note> favorites = project(groups.members(new NoteGroups.Scope(NoteGroups.Group.FAVORITE, "")));
        group(next, Group.FAVORITE, "Favorite", favorites, favorites.size());
        Scope tagsScope = new Scope(Group.TAGS, "");
        branch(next, "group:TAGS", tagsScope, "Tags", groups.tagCount(), 0);
        if (expanded.contains("group:TAGS")) for (NoteGroups.Tag tag : groups.tags()) tag(next, tag, 1);
        List<Note> trashed = project(groups.members(new NoteGroups.Scope(NoteGroups.Group.TRASH, "")));
        group(next, Group.TRASH, "Trash", trashed, trashed.size());
        rows = List.copyOf(next);
        int selectedIndex = -1;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).value().key().equals(selectedKey)) { selectedIndex = i; break; }
        if (selectedIndex < 0) {
            String fallback = scope.tag().isEmpty() ? "group:" + scope.group() : "tag:" + scope.tag();
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).value().key().equals(fallback)) { selectedIndex = i; break; }
        }
        treeState = new TreeView.State(Math.max(0, selectedIndex), treeState.firstVisibleIndex(), treeState.horizontalOffset());
        prepared = new TreeView<>(rows, treeState);
    }
    private List<Note> project(List<NoteGroups.Note> grouped) { return grouped.stream().map(note -> byId.get(note.id())).toList(); }
    private void group(ArrayList<TreeView.Item<Row>> items, Group group, String label, List<Note> contents, int count) {
        Scope scope = new Scope(group, ""); String key = "group:" + group;
        branch(items, key, scope, label, count, 0);
        if (expanded.contains(key)) for (Note note : contents) leaf(items, key, scope, note, 1);
    }
    private void tag(ArrayList<TreeView.Item<Row>> items, NoteGroups.Tag tag, int depth) {
        String key = "tag:" + tag.path(); Scope scope = new Scope(Group.TAGS, tag.path());
        branch(items, key, scope, tag.label(), tag.notes().size(), depth);
        if (expanded.contains(key)) {
            for (NoteGroups.Tag child : tag.children()) tag(items, child, depth + 1);
            for (Note note : project(tag.notes())) leaf(items, key, scope, note, depth + 1);
        }
    }
    private void branch(ArrayList<TreeView.Item<Row>> items, String key, Scope scope, String label, int count, int depth) {
        items.add(new TreeView.Item<>(new Row(key, scope, null), TerminalPlainText.singleLine(label) + " (" + count + ")",
            depth, expanded.contains(key) ? TreeView.Kind.EXPANDED : TreeView.Kind.COLLAPSED));
    }
    private void leaf(ArrayList<TreeView.Item<Row>> items, String parent, Scope scope, Note note, int depth) {
        boolean fallback = sort != Sort.CREATED && note.modified() == null && note.fileModified() != null;
        Instant date = sort == Sort.CREATED ? note.created() : fallback ? note.fileModified() : note.modified();
        String detail = dates ? date == null ? UiSymbols.cell('—') : (fallback ? "File date: " : "") + formatDate(date) : "";
        String label = TerminalPlainText.singleLine(note.title()) + (note.dirty() ? " *" : "") + (!note.warning().isEmpty() ? " !" : "");
        items.add(new TreeView.Item<>(new Row(parent + ":note:" + note.path(), scope, note), label, depth, TreeView.Kind.LEAF, detail));
    }
    private static String formatDate(Instant date) { return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(date); }
    private Action select(TreeView.State next) {
        treeState = next;
        Row row = selected();
        if (row != null && row.note() == null && !scope.equals(row.scope())) {
            scope = row.scope(); return new Action(Kind.SCOPE_CHANGED, null, scope);
        }
        return none();
    }
    private Action adopt(TreeView.Action<Row> action, long now) {
        if (action instanceof TreeView.StateChanged<Row> changed) return select(changed.state());
        if (action instanceof TreeView.ExpansionRequested<Row> change) {
            Action selected = select(change.state());
            if (change.expand()) expanded.add(change.value().key()); else expanded.remove(change.value().key());
            rebuild(); return selected;
        }
        if (action instanceof TreeView.ItemPressed<Row> pressed) {
            Action selected = select(pressed.state());
            boolean twice = clicks.press(pressed.value().key(), now);
            if (twice) return activate(pressed.value());
            return selected;
        }
        if (action instanceof TreeView.Activated<Row> activated) return activate(activated.value());
        return none();
    }
    private Action activate(Row row) {
        if (row.note() != null) return new Action(Kind.OPEN, row.note().path(), scope);
        if (!expanded.remove(row.key())) expanded.add(row.key());
        boolean changed = !scope.equals(row.scope()); scope = row.scope(); rebuild();
        return changed ? new Action(Kind.SCOPE_CHANGED, null, scope) : none();
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) {
        int footer = bounds.height() >= 2 ? 1 : 0;
        var tree = prepared.layout(new Rect(bounds.x(), bounds.y(), bounds.width(), bounds.height() - footer), treeState);
        treeState = tree.state();
        ListView.Placement menu = null;
        if (menuOpen()) {
            int width = Math.min(25, bounds.width()), height = Math.min(menuCommands.size(), bounds.height());
            Rect menuBounds = new Rect(Math.max(bounds.x(), Math.min(menuX, bounds.rightExclusive() - width)),
                Math.max(bounds.y(), Math.min(menuY, bounds.bottomExclusive() - height)), width, height);
            menu = new ListView(menuCommands.size(), index -> menuLabel(menuCommands.get(index)), menuState).layout(menuBounds);
            menuState = menu.state();
        }
        return new Placement(this, bounds, tree, menu, focused && enabled, enabled, footer);
    }
    private String menuLabel(Command command) {
        return switch (command) {
            case OPEN -> "Open"; case PROPERTIES -> UiSymbols.label("Note properties…");
            case FAVORITE -> menuNote != null && menuNote.favorite() ? "Remove favorite" : "Favorite";
            case TRASH -> "Move to Trash"; case RESTORE -> "Restore"; case DELETE -> UiSymbols.label("Delete permanently…");
            case CREATE -> UiSymbols.label("New note…"); case ATTACHMENTS -> UiSymbols.label("Attachments…");
            case REFRESH -> "Refresh notes"; case SETTINGS -> UiSymbols.label("Folder settings…");
            default -> command.name();
        };
    }
    record Placement(NotesPanel panel, Rect bounds, TreeView.Placement<Row> tree, ListView.Placement menu,
                     boolean focused, boolean enabled, int footer) implements PlacedPointerCapture<Action> {
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {
            tree.paint(canvas, theme, new WidgetState(focused && !panel.menuOpen(), enabled));
            if (footer != 0) CellText.drawClipped(canvas, bounds.x(), bounds.bottomExclusive() - 1, panel.status(),
                theme.resolveStyle(WidgetThemeKeys.LIST_ITEM), bounds.width());
            if (menu != null) menu.paint(canvas, theme, new WidgetState(enabled, enabled));
        }
        @Override public InteractionResult<Action> handle(TuiInputEvent event, FocusContext context) {
            panel.clicks.beforeInput(event);
            if (!enabled || !context.enabled()) return InteractionResult.ignored();
            if (menu != null) {
                if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ESCAPE) {
                    panel.closeMenu(); return InteractionResult.output(panel.none());
                }
                if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                    && !menu.bounds().contains(pointer.column(), pointer.row())) {
                    panel.closeMenu(); return InteractionResult.output(panel.none());
                }
                return menu.handle(event, new FocusContext(true, true, context.space())).mapOutput(action -> {
                    if (action instanceof ListView.StateChanged changed) panel.menuState = changed.state();
                    else if (action instanceof ListView.ItemPressed pressed) {
                        panel.menuState = pressed.state(); return choose(pressed.itemIndex());
                    } else if (action instanceof ListView.Activated activated) return choose(activated.itemIndex());
                    return panel.none();
                });
            }
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                && pointer.button() == PointerEvent.Button.RIGHT && tree.contentBounds().contains(pointer.column(), pointer.row())) {
                int index = tree.state().firstVisibleIndex() + pointer.row() - tree.contentBounds().y();
                if (index >= panel.rows.size()) return InteractionResult.handled();
                Action selection = panel.select(new TreeView.State(index, tree.state().firstVisibleIndex(), tree.state().horizontalOffset()));
                Row row = panel.selected(); panel.menuNote = row.note(); panel.menuScope = panel.scope;
                ArrayList<Command> commands = new ArrayList<>();
                if (row.note() != null) {
                    commands.addAll(List.of(Command.OPEN, Command.PROPERTIES, Command.FAVORITE, Command.ATTACHMENTS));
                    commands.add(row.note().deleted() ? Command.RESTORE : Command.TRASH);
                    if (row.note().deleted()) commands.add(Command.DELETE);
                }
                if (panel.scope.group() != Group.TRASH) commands.add(Command.CREATE);
                commands.addAll(List.of(Command.REFRESH, Command.SETTINGS));
                panel.menuCommands = List.copyOf(commands); panel.menuState = ListView.State.initial();
                panel.menuX = pointer.column(); panel.menuY = pointer.row();
                return InteractionResult.output(selection);
            }
            return tree.handle(event, new FocusContext(context.focused() && focused, true, context.space()))
                .mapOutput(action -> panel.adopt(action, System.nanoTime()));
        }
        private Action choose(int index) {
            Command command = panel.menuCommands.get(index); Note note = panel.menuNote; Scope scope = panel.menuScope;
            panel.closeMenu(); return panel.command(command, note, scope);
        }
        @Override public boolean pointerCaptureActive() { return menu != null ? menu.pointerCaptureActive() : tree.pointerCaptureActive(); }
        @Override public InteractionResult<Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            if (menu != null) return menu.cancelPointerCapture(reason).mapOutput(action -> {
                if (action instanceof ListView.StateChanged changed) panel.menuState = changed.state();
                return panel.none();
            });
            return tree.cancelPointerCapture(reason).mapOutput(action -> panel.adopt(action, System.nanoTime()));
        }
        PlacedPointerCapture<Action> captureTarget() { return this; }
    }
}
