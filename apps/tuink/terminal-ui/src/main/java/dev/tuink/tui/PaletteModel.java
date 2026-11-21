package dev.tuink.tui;

import dev.tuiframe.widget.ToolPalette;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** Built-in palette identities and retained presentation state; service lifetime belongs to the window. */
final class PaletteModel {
    enum Mode { FILES, NOTES }
    enum Id {
        FILES(SidebarState.Content.FOLDERS, "Files"), FILE_SEARCH(SidebarState.Content.SEARCH, "Search"),
        NOTES(SidebarState.Content.FOLDERS, "Notes"), NOTE_SEARCH(SidebarState.Content.SEARCH, "Search"),
        GIT(SidebarState.Content.GIT, "Git");
        final SidebarState.Content slot;
        final String title;
        Id(SidebarState.Content slot, String title) { this.slot = slot; this.title = title; }
    }
    static final class Palette {
        final Id id;
        int height;
        boolean expanded, hints = true;
        ToolPalette.State header = ToolPalette.State.initial();
        Palette(Id id, int height, boolean expanded) { this.id = id; this.height = height; this.expanded = expanded; }
    }
    private final EnumMap<Id, Palette> palettes = new EnumMap<>(Id.class);
    private final EnumMap<Mode, ArrayList<Id>> orders = new EnumMap<>(Mode.class);
    PaletteModel() {
        palettes.put(Id.FILES, new Palette(Id.FILES, 6, true));
        palettes.put(Id.FILE_SEARCH, new Palette(Id.FILE_SEARCH, 18, false));
        palettes.put(Id.NOTES, new Palette(Id.NOTES, 6, true));
        palettes.put(Id.NOTE_SEARCH, new Palette(Id.NOTE_SEARCH, 18, true));
        palettes.put(Id.GIT, new Palette(Id.GIT, 14, true));
        orders.put(Mode.FILES, new ArrayList<>(List.of(Id.FILES, Id.FILE_SEARCH)));
        orders.put(Mode.NOTES, new ArrayList<>(List.of(Id.NOTES, Id.NOTE_SEARCH)));
    }
    Palette palette(Id id) { return palettes.get(id); }
    void enableGit() {
        for (var order : orders.values()) if (!order.contains(Id.GIT)) order.add(Id.GIT);
    }
    boolean gitEnabled() { return orders.get(Mode.FILES).contains(Id.GIT); }
    Palette palette(Mode mode, SidebarState.Content slot) {
        return active(mode).stream().filter(palette -> palette.id.slot == slot).findFirst().orElseThrow();
    }
    List<Palette> active(Mode mode) { return orders.get(mode).stream().map(palettes::get).toList(); }
    void move(Mode mode, SidebarState.Content slot, int distance) {
        var order = orders.get(mode); Id id = palette(mode, slot).id;
        int from = order.indexOf(id), to = Math.max(0, Math.min(order.size() - 1, from + distance));
        if (from != to) { order.remove(from); order.add(to, id); }
    }
    void position(Mode mode, SidebarState.Content slot, SidebarState.Content other, boolean before) {
        var order = orders.get(mode); Id id = palette(mode, slot).id, anchor = palette(mode, other).id;
        if (id == anchor) return;
        order.remove(id); order.add(order.indexOf(anchor) + (before ? 0 : 1), id);
    }
}
