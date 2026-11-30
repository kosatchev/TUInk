package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySnapshot.*;
import dev.tuink.workbench.git.RepositoryCoordinator;
import dev.tuiframe.explorer.file.FileTreeModel;
import dev.tuiframe.widget.TreeView;
import dev.tuiframe.widget.WidgetStyleRole;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Cached adapter from saved repository observations to generic tree presentation data. No filesystem reads. */
final class GitTreeDecorations {
    static final WidgetStyleRole ADDED = new WidgetStyleRole("tuink.git.tree.added"),
        MODIFIED = new WidgetStyleRole("tuink.git.tree.modified"), DELETED = new WidgetStyleRole("tuink.git.tree.deleted"),
        CONFLICT = new WidgetStyleRole("tuink.git.tree.conflict"), UNTRACKED = new WidgetStyleRole("tuink.git.tree.untracked");
    static final int MAX_PATHS = 50_000;
    private final int maximumPaths;
    private static final String CODES = "AMDRCT!?";
    private RepositoryCoordinator.Observation observation;
    private Map<Path, TreeView.Decoration> rows = Map.of();
    private Map<Path, Mark> marks = Map.of();
    private Map<Path, RepositorySnapshot.Entry> deleted = Map.of();
    private java.util.Set<Path> virtualFiles = java.util.Set.of();
    java.util.Set<Path> virtualFiles() { return virtualFiles; }
    RepositorySnapshot.Entry deleted(Path path) { return deleted.get(path); }
    private boolean limited;
    private String header = "", notice = "";
    GitTreeDecorations() { this(MAX_PATHS); }
    GitTreeDecorations(int maximumPaths) {
        if (maximumPaths < 1) throw new IllegalArgumentException("Invalid decoration limit"); this.maximumPaths = maximumPaths;
    }
    void clear() { observation = null; rows = Map.of(); marks = Map.of(); deleted = Map.of(); virtualFiles = java.util.Set.of(); limited = false; header = notice = ""; }

    Map<Path, TreeView.Decoration> rows() { return rows; }
    String header() { return header; }
    String notice() { return notice; }
    void adopt(RepositoryCoordinator.Observation value) {
        if (Objects.equals(observation, value)) return;
        boolean rebuild = observation == null || observation.generation() != value.generation()
            || !Objects.equals(observation.workingFolder(), value.workingFolder()) || observation.result() != value.result();
        observation = value;
        if (rebuild) {
            rows = Map.of(); marks = Map.of(); deleted = Map.of(); virtualFiles = java.util.Set.of(); limited = false;
            if (value.workingFolder() != null && value.result() instanceof RepositoryService.Ready ready) build(ready.snapshot(), Path.of(URI.create(value.workingFolder())));
        }
        header = notice = "";
        if (value.workingFolder() == null) return;
        if (value.refreshing()) {
            header = value.result() == null ? UiSymbols.label(" · Git loading") : UiSymbols.label(" · Git refreshing");
            if (limited) header += UiSymbols.label(" · partial");
            notice = value.result() instanceof RepositoryService.Ready ? UiSymbols.label("Git refreshing · previous marks") : UiSymbols.label("Reading Git status…");
        }
        else if (value.result() instanceof RepositoryService.Failure) { header = UiSymbols.label(" · Git error"); notice = UiSymbols.label("Git unavailable · Alt+G details"); }
        else if (value.result() instanceof RepositoryService.Cancelled) { header = UiSymbols.label(" · Git cancelled"); notice = UiSymbols.label("Git cancelled · Alt+R refresh"); }
        else if (value.result() instanceof RepositoryService.NotRepository) header = UiSymbols.label(" · no Git");
        else if (limited) { header = UiSymbols.label(" · Git partial"); notice = UiSymbols.label("Git partial · Alt+G details"); }
    }
    String selectionStatus(FileTreeModel.Entry entry) {
        if (observation == null || observation.workingFolder() == null || entry == null
            || entry.kind() == FileTreeModel.Kind.PARENT || entry.kind() == FileTreeModel.Kind.ERROR) return "";
        if (!notice.isEmpty()) return notice;
        if (!(observation.result() instanceof RepositoryService.Ready)) return "";
        if (entry.virtual() && entry.kind() == FileTreeModel.Kind.FILE)
            return UiSymbols.label("Git deleted file · Enter: last saved version · Explorer: Diff / Restore");
        var mark = marks.get(entry.path());
        if (mark == null) return UiSymbols.label("Git: no saved changes reported · unsaved buffers are separate");
        return mark.directory() ? "Git descendants: " + names(mark.all()) + UiSymbols.label(" · deleted paths are shown in Files")
            : "Git " + mark.badge() + UiSymbols.label(" · index: ") + names(mark.index()) + UiSymbols.label(" · disk: ") + names(mark.disk()) + UiSymbols.label(" · Alt+G details");
    }
    private void build(RepositorySnapshot snapshot, Path viewRoot) {
        Path repository = Path.of(URI.create(snapshot.location().workTree()));
        Path physicalRoot = Path.of(URI.create(snapshot.physicalWorkingFolder()));
        var built = new HashMap<Path, Mark>(); var missing = new HashMap<Path, RepositorySnapshot.Entry>(); limited = snapshot.truncated();
        built.put(viewRoot, new Mark(0, 0, 0, true, false));
        if (!physicalRoot.startsWith(repository)) limited = true;
        String prefix = snapshot.location().workTree(); if (!prefix.endsWith("/")) prefix += "/";
        for (var entry : snapshot.entries()) {
            try {
                Path physical = resolve(prefix, entry.path());
                var mark = mark(entry);
                if (physical.startsWith(physicalRoot)) {
                    Path visible = viewRoot.resolve(physicalRoot.relativize(physical));
                    merge(built, viewRoot, new Mark(0, 0, mark.all(), true, false));
                    merge(built, visible, mark);
                    if (!entry.submodule().present() && (entry.index() == Change.DELETED || entry.workTree() == Change.DELETED)
                        && missing.size() < maximumPaths) missing.put(visible, entry);
                    parents(built, visible.getParent(), viewRoot, mark.all());
                }
                if (entry.originalPath() != null) {
                    Path original = resolve(prefix, entry.originalPath());
                    if (original.startsWith(physicalRoot)) {
                        merge(built, viewRoot, new Mark(0, 0, bit('R'), true, false));
                        parents(built, viewRoot.resolve(physicalRoot.relativize(original)).getParent(), viewRoot, bit('R'));
                    }
                }
            } catch (IllegalArgumentException unsupported) { limited = true; }
        }
        if (limited) merge(built, viewRoot, new Mark(0, 0, 0, true, true));
        built.entrySet().removeIf(entry -> entry.getValue().all() == 0 && !entry.getValue().partial());
        marks = Map.copyOf(built); deleted = Map.copyOf(missing); virtualFiles = java.util.Set.copyOf(missing.keySet());
        var decorations = new HashMap<Path, TreeView.Decoration>();
        built.forEach((path, mark) -> decorations.put(path, new TreeView.Decoration(mark.badge(), style(mark.all()))));
        rows = Map.copyOf(decorations);
    }
    private void merge(Map<Path, Mark> map, Path path, Mark value) {
        if (map.containsKey(path) || map.size() < maximumPaths) map.merge(path, value, Mark::merge);
        else limited = true;
    }
    private void parents(Map<Path, Mark> map, Path path, Path root, int flags) {
        while (path != null && path.startsWith(root)) {
            if (!map.containsKey(path) && map.size() >= maximumPaths) { limited = true; return; }
            merge(map, path, new Mark(0, 0, flags, true, false));
            if (path.equals(root)) break;
            path = path.getParent();
        }
    }
    /** Percent encoding keeps native filename bytes distinct, including invalid UTF-8; labels are never paths. */
    static Path resolve(String rootUri, GitPath path) {
        var encoded = new StringBuilder(rootUri); String hex = "0123456789ABCDEF";
        for (byte raw : path.bytes()) {
            int value = raw & 255;
            if (value == '/' || value >= 'a' && value <= 'z' || value >= 'A' && value <= 'Z' || value >= '0' && value <= '9'
                || value == '-' || value == '_' || value == '.' || value == '~') encoded.append((char) value);
            else encoded.append('%').append(hex.charAt(value >>> 4)).append(hex.charAt(value & 15));
        }
        return Path.of(URI.create(encoded.toString()));
    }
    private static Mark mark(Entry entry) {
        int index = change(entry.index()), disk = change(entry.workTree());
        if (entry.conflict()) index = disk = bit('!');
        else if (entry.submodule().present() && (entry.submodule().commitChanged() || entry.submodule().trackedDirty() || entry.submodule().untrackedDirty()) && disk == 0) disk = bit('M');
        return new Mark(index, disk, 0, false, false);
    }
    private static int change(Change value) { return switch (value) {
        case NONE -> 0; case ADDED -> bit('A'); case MODIFIED -> bit('M'); case DELETED -> bit('D'); case RENAMED -> bit('R');
        case COPIED -> bit('C'); case TYPE_CHANGED -> bit('T'); case UNMERGED -> bit('!'); case UNTRACKED -> bit('?');
    }; }
    private static int bit(char code) { return 1 << CODES.indexOf(code); }
    private static WidgetStyleRole style(int flags) {
        if ((flags & bit('!')) != 0) return CONFLICT;
        if ((flags & bit('D')) != 0) return DELETED;
        if ((flags & (bit('M') | bit('R') | bit('C') | bit('T'))) != 0) return MODIFIED;
        if ((flags & bit('?')) != 0) return UNTRACKED;
        return flags == 0 ? null : ADDED;
    }
    private static String names(int flags) {
        if (flags == 0) return "unchanged";
        var names = new ArrayList<String>(); String[] labels = {"added", "modified", "deleted", "renamed", "copied", "type changed", "conflict", "untracked"};
        for (int i = 0; i < CODES.length(); i++) if ((flags & 1 << i) != 0) names.add(labels[i]);
        return String.join(", ", names);
    }
    private record Mark(int index, int disk, int descendants, boolean directory, boolean partial) {
        int all() { return index | disk | descendants; }
        Mark merge(Mark other) { return new Mark(index | other.index, disk | other.disk, descendants | other.descendants, directory || other.directory, partial || other.partial); }
        private static char single(int flags) { return flags == 0 ? '.' : Integer.bitCount(flags) == 1 ? CODES.charAt(Integer.numberOfTrailingZeros(flags)) : '*'; }
        String badge() {
            if (!directory) return index == 0 && disk == bit('?') ? "[??]" : "[" + single(index) + single(disk) + "]";
            var value = new StringBuilder("["); for (int i = 0; i < CODES.length(); i++) if ((all() & 1 << i) != 0) value.append(CODES.charAt(i));
            if (partial) value.append(UiSymbols.cell('…')); return value.append(']').toString();
        }
    }
}
