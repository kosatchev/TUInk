package dev.tuink.tui;

import dev.tuiframe.widget.ToolPalette;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** Independent palette identities, filtered by the current directory's capabilities. */
final class PaletteModel {
    enum Id {
        FILES(SidebarState.Content.FOLDERS, "Files"), FILE_SEARCH(SidebarState.Content.SEARCH, "File Search"),
        NOTES(SidebarState.Content.NOTES, "Notes"), NOTE_SEARCH(SidebarState.Content.NOTE_SEARCH, "Note Search"),
        GIT(SidebarState.Content.GIT, "Git Changes"), GIT_BRANCHES(SidebarState.Content.GIT_BRANCHES, "Git Branches & Tags"),
        HISTORY(SidebarState.Content.HISTORY, "History");
        final SidebarState.Content slot;
        final String title;
        Id(SidebarState.Content slot, String title) { this.slot = slot; this.title = title; }
    }
    static final class Palette {
        final Id id;
        int height;
        boolean expanded, hints = true, expansionSpecified = true;
        ToolPalette.State header = ToolPalette.State.initial();
        Palette(Id id, int height, boolean expanded) { this.id = id; this.height = height; this.expanded = expanded; }
    }
    private final EnumMap<Id, Palette> palettes = new EnumMap<>(Id.class);
    private final ArrayList<Id> order = new ArrayList<>(List.of(Id.FILES, Id.FILE_SEARCH, Id.NOTES, Id.NOTE_SEARCH, Id.GIT, Id.GIT_BRANCHES, Id.HISTORY));
    private boolean files, git, notes, history;
    PaletteModel() {
        palettes.put(Id.FILES, new Palette(Id.FILES, 6, true));
        palettes.put(Id.FILE_SEARCH, new Palette(Id.FILE_SEARCH, 18, false));
        palettes.put(Id.NOTES, new Palette(Id.NOTES, 6, true));
        palettes.get(Id.NOTES).expansionSpecified = false;
        palettes.put(Id.NOTE_SEARCH, new Palette(Id.NOTE_SEARCH, 18, false));
        palettes.put(Id.GIT, new Palette(Id.GIT, 14, true));
        palettes.put(Id.GIT_BRANCHES, new Palette(Id.GIT_BRANCHES, 14, false));
        palettes.put(Id.HISTORY, new Palette(Id.HISTORY, 14, false));
    }
    Palette palette(Id id) { return palettes.get(id); }
    void files(boolean available) { files = available; }
    void git(boolean available) { git = available; }
    void notes(boolean available) { notes = available; }
    void history(boolean available) { history = available; }
    boolean gitEnabled() { return git; }
    boolean notesEnabled() { return notes; }
    boolean historyEnabled() { return history; }
    List<Id> order() { return List.copyOf(order); }
    void order(List<dev.tuink.tui.flow.PalettePreferences.Id> value) {
        order.clear(); value.forEach(id -> order.add(Id.valueOf(id.name())));
    }
    Palette palette(SidebarState.Content slot) {
        return palettes.values().stream().filter(palette -> palette.id.slot == slot).findFirst().orElseThrow();
    }
    List<Palette> active() {
        return order.stream().filter(id -> switch (id) {
            case FILES, FILE_SEARCH -> files;
            case NOTES, NOTE_SEARCH -> notes;
            case GIT, GIT_BRANCHES -> git;
            case HISTORY -> history;
        }).map(palettes::get).toList();
    }
    void move(SidebarState.Content slot, int distance) {
        var active = active().stream().map(palette -> palette.id).toList();
        Id id = palette(slot).id; int from = active.indexOf(id);
        if (from < 0) return;
        Id other = active.get(Math.max(0, Math.min(active.size() - 1, from + distance)));
        if (other != id) position(slot, other.slot, distance < 0);
    }
    void position(SidebarState.Content slot, SidebarState.Content other, boolean before) {
        Id id = palette(slot).id, anchor = palette(other).id;
        if (id == anchor) return;
        order.remove(id); order.add(order.indexOf(anchor) + (before ? 0 : 1), id);
    }
}
