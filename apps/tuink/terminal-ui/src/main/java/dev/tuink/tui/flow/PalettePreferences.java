package dev.tuink.tui.flow;

import java.util.Objects;
import java.util.List;
import java.util.HashSet;

/** Retained layout for all palettes, independently of their current availability. */
public record PalettePreferences(int width, int filesHeight, int searchHeight, boolean filesExpanded,
                                 boolean searchExpanded, boolean searchFirst, Maximized maximized, boolean visible,
                                 boolean filesHints, boolean searchHints,
                                 List<ContextPalette> contextual, List<Id> order, Layout layout, Id singlePalette) {
    public enum Id { FILES, FILE_SEARCH, NOTES, NOTE_SEARCH, GIT, GIT_BRANCHES, HISTORY }
    public enum Maximized { NONE, FILES, SEARCH, NOTES, NOTE_SEARCH, GIT, GIT_BRANCHES, HISTORY }
    public enum Layout {
        SINGLE("Single"), EQUAL("Equal"), CUSTOM("Custom");
        private final String label;
        Layout(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record ContextPalette(Id id, int height, boolean expanded, boolean hints, boolean expansionSpecified) {
        public ContextPalette {
            Objects.requireNonNull(id);
            if (!expansionSpecified && id != Id.NOTES) throw new IllegalArgumentException("only Notes uses vault expansion defaults");
            if (!expansionSpecified) expanded = true;
            if (id == Id.FILES || id == Id.FILE_SEARCH || height < 1 || height > 10_000)
                throw new IllegalArgumentException("invalid contextual palette");
        }
    }
    public PalettePreferences {
        if (width < 16 || width > 10_000 || filesHeight < 1 || filesHeight > 10_000 || searchHeight < 1 || searchHeight > 10_000)
            throw new IllegalArgumentException("palette sizes out of range");
        Objects.requireNonNull(maximized);
        Objects.requireNonNull(layout); Objects.requireNonNull(singlePalette);
        contextual = List.copyOf(contextual); order = List.copyOf(order);
        if (contextual.size() != 5 || contextual.stream().map(ContextPalette::id).distinct().count() != 5)
            throw new IllegalArgumentException("each contextual palette is required exactly once");
        if (order.size() != Id.values().length || new HashSet<>(order).size() != Id.values().length)
            throw new IllegalArgumentException("each palette is required exactly once in the order");
        if (searchFirst != (order.indexOf(Id.FILE_SEARCH) < order.indexOf(Id.FILES)))
            throw new IllegalArgumentException("searchFirst conflicts with palette order");
    }
    public static List<Id> defaultOrder(boolean searchFirst) {
        return searchFirst ? List.of(Id.FILE_SEARCH, Id.FILES, Id.NOTES, Id.NOTE_SEARCH, Id.GIT, Id.GIT_BRANCHES, Id.HISTORY)
            : List.of(Id.values());
    }
    public static List<ContextPalette> defaultContextual() {
        return List.of(new ContextPalette(Id.NOTES, 6, true, true, false),
            new ContextPalette(Id.NOTE_SEARCH, 18, false, true, true),
            new ContextPalette(Id.GIT, 14, true, true, true),
            new ContextPalette(Id.GIT_BRANCHES, 14, false, true, true),
            new ContextPalette(Id.HISTORY, 14, false, true, true));
    }
    public static PalettePreferences defaults() {
        return new PalettePreferences(30, 6, 18, true, false, false, Maximized.NONE, false, true, true,
            defaultContextual(), defaultOrder(false), Layout.CUSTOM, Id.FILES);
    }
}
