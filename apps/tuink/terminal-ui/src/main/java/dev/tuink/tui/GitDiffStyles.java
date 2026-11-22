package dev.tuink.tui;

import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.WidgetStyleRole;

/** Semantic Git colors; monochrome preserves signs, disclosure arrows and emphasis. */
final class GitDiffStyles {
    static final WidgetStyleRole FILE = role("file"), TITLE = role("title"), MUTED = role("muted"),
        HUNK = role("hunk"), ADDED = role("added"), REMOVED = role("removed"), MODIFIED = role("modified"),
        ADDITION = role("addition"), DELETION = role("deletion");
    private static WidgetStyleRole role(String name) { return new WidgetStyleRole("tuink.git.diff." + name); }
    static WidgetStyleRole marker(char status) {
        return status == 'A' ? ADDED : status == 'D' ? REMOVED : status == 'R' || status == 'C' ? HUNK : MODIFIED;
    }
    static CellStyle resolve(WidgetStyleRole role, CellStyle body, boolean colored) {
        if (!java.util.List.of(FILE, TITLE, MUTED, HUNK, ADDED, REMOVED, MODIFIED, ADDITION, DELETION).contains(role)) return null;
        boolean heading = role.equals(FILE) || role.equals(TITLE);
        if (!colored) return new CellStyle(body.fg(), body.bg(), heading || role.equals(ADDITION) || role.equals(DELETION), role.equals(HUNK));
        boolean light = body.bg() == CellColor.WHITE || body.bg() == CellColor.BRIGHT_WHITE;
        CellColor fg = role.equals(ADDED) || role.equals(ADDITION) ? light ? CellColor.GREEN : CellColor.BRIGHT_GREEN
            : role.equals(REMOVED) || role.equals(DELETION) ? light ? CellColor.RED : CellColor.BRIGHT_RED
            : role.equals(MODIFIED) ? light ? CellColor.YELLOW : CellColor.BRIGHT_YELLOW
            : role.equals(HUNK) ? light ? CellColor.BLUE : CellColor.CYAN
            : role.equals(MUTED) ? light ? CellColor.BRIGHT_BLACK : CellColor.BRIGHT_BLACK : body.fg();
        CellColor bg = role.equals(ADDITION) || role.equals(DELETION) ? light ? CellColor.GRAY_238 : CellColor.DARK_GRAY : body.bg();
        return new CellStyle(fg, bg, heading, false);
    }
    private GitDiffStyles() {}
}
