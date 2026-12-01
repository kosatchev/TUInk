package dev.tuiframe.widget;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.text.TerminalPlainText;

/** Shared message appearance; applications decide which operation owns the message. */
public final class DialogMessage {
    private DialogMessage() {}
    public static void paint(Canvas canvas, Theme theme, Rect bounds, String message, boolean error) {
        if (message == null || message.isBlank() || bounds.isEmpty()) return;
        var style = theme.resolveStyle(error ? WidgetThemeKeys.MODAL_ERROR : WidgetThemeKeys.MODAL_BODY);
        CellText.drawClipped(canvas, bounds.x(), bounds.y(), TerminalPlainText.singleLine(message), style, bounds.width());
    }
}
