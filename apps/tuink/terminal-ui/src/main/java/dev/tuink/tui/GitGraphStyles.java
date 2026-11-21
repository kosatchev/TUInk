package dev.tuink.tui;

import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.WidgetStyleRole;
import java.util.List;

/** Lane colors are application presentation roles, independent of saved-file status. */
final class GitGraphStyles {
    private static final List<CellColor> COLORS = List.of(CellColor.GREEN, CellColor.CYAN,
        CellColor.MAGENTA, CellColor.YELLOW, CellColor.BLUE, CellColor.RED);
    static final List<WidgetStyleRole> LANES = java.util.stream.IntStream.range(0, COLORS.size())
        .mapToObj(index -> new WidgetStyleRole("tuink.git.graph.lane." + index)).toList();
    static CellStyle resolve(WidgetStyleRole role, CellStyle body, boolean colored) {
        int index = LANES.indexOf(role); if (index < 0) return null;
        var ink = colored && COLORS.get(index) != body.bg() ? COLORS.get(index) : CellColor.DEFAULT;
        return new CellStyle(ink, body.bg(), true, false);
    }
    private GitGraphStyles() {}
}
