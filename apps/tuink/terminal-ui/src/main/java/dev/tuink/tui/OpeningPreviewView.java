package dev.tuink.tui;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import dev.tuink.tui.ui.NotificationPresentation;
import java.util.List;
import java.util.Locale;

/** Bounded read-only opening viewport. No editing model, storage handle or worker is retained here. */
final class OpeningPreviewView {
    record Anchor(boolean tail, int offset) {
        int line(int count) { return Math.max(0, Math.min(count - 1, tail ? count + offset : offset)); }
    }

    record Frame(DocumentOpenPreview preview, Rect body, Rect scrollbar, Rect cancel,
                 int first, int left, int thumbRow, int gutterWidth) {}

    private DocumentOpenPreview preview;
    private int first;
    private int left;
    private boolean dragging;
    private Frame frame;

    boolean adopt(DocumentOpenPreview next) {
        if (preview == next) return false;
        Anchor anchor = anchor();
        boolean had = preview != null;
        preview = next;
        if (had && next != null) first = anchor.tail()
            ? Math.max(0, headCount() + 1 + tailCount() + anchor.offset()) : anchor.offset();
        return true;
    }

    DocumentOpenPreview preview() { return preview; }
    boolean dragging() { return dragging; }
    void cancelDrag() { dragging = false; }
    private int headCount() { return preview == null ? 0 : preview.headLines().size(); }
    private int tailCount() { return preview == null ? 0 : preview.tailLines().size(); }
    private int total() { return preview == null ? 0 : headCount() + 1 + tailCount(); }
    private int height() { return frame == null ? 1 : Math.max(1, frame.body().height()); }
    private int maximum() { return Math.max(0, total() - height()); }

    Anchor anchor() {
        int head = headCount();
        return first > head ? new Anchor(true, first - head - 1 - tailCount())
            : new Anchor(false, Math.min(first, Math.max(0, head - 1)));
    }

    String status() {
        String part = first > headCount() ? "конец" : "начало";
        String encoding = preview == null ? "" : " · " + preview.encodingName()
            + (preview.provisionalEncoding() ? "?" : "");
        return "Предпросмотр · " + part + " · только чтение" + encoding;
    }

    static String progress(StorageOperation.Progress progress, boolean preview, int width) {
        String amount = progress.totalBytes() < 0 ? size(progress.completedBytes())
            : pair(progress.completedBytes(), progress.totalBytes());
        String base = "Подготовка файла: " + amount + (preview ? " · предпросмотр" : "") + " · Esc — отмена";
        String button = " [Cancel]";
        if (width < CellText.width(button)) return NotificationPresentation.fit("Esc — отмена", width);
        int available = Math.max(0, width - CellText.width(button));
        return CellText.fit(NotificationPresentation.fit(base, available), available) + button;
    }

    private static String size(long bytes) {
        long unit = bytes >= (1L << 30) ? 1L << 30 : 1L << 20;
        return String.format(Locale.ROOT, "%.1f", (double) bytes / unit).replace('.', ',')
            + (unit == (1L << 30) ? " ГиБ" : " МиБ");
    }

    private static String pair(long completed, long total) {
        long unit = total >= (1L << 30) ? 1L << 30 : 1L << 20;
        return String.format(Locale.ROOT, "%.1f / %.1f", (double) completed / unit, (double) total / unit)
            .replace('.', ',') + (unit == (1L << 30) ? " ГиБ" : " МиБ");
    }

    Frame prepare(Rect bounds, Rect notification, boolean showCancel) {
        Rect scrollbar = bounds.width() < 2 ? new Rect(0, 0, 0, 0)
            : new Rect(bounds.rightExclusive() - 1, bounds.y(), 1, bounds.height());
        Rect body = new Rect(bounds.x(), bounds.y(), Math.max(0, bounds.width() - scrollbar.width()), bounds.height());
        first = Math.max(0, Math.min(first, Math.max(0, total() - Math.max(1, body.height()))));
        int half = Math.max(1, bounds.height() / 2);
        int thumb = first <= headCount()
            ? bounds.y() + fraction(first, Math.max(1, headCount() - body.height()), Math.max(0, half - 1))
            : bounds.y() + half + fraction(first - headCount() - 1,
                Math.max(1, tailCount() - body.height()), Math.max(0, bounds.height() - half - 1));
        thumb = Math.max(bounds.y(), Math.min(bounds.bottomExclusive() - 1, thumb));
        int digits = Integer.toString(Math.max(headCount(), tailCount())).length();
        Rect cancel = showCancel && notification.width() >= 9
            ? new Rect(notification.rightExclusive() - 8, notification.y(), 8, notification.height()) : new Rect(0, 0, 0, 0);
        return frame = new Frame(preview, body, scrollbar, cancel, first, left, thumb,
            Math.min(body.width(), digits + 3));
    }

    private static int fraction(int value, int maximum, int extent) {
        return (int) Math.min(extent, Math.max(0, (long) value * extent / maximum));
    }

    boolean navigate(TuinkCommand command) {
        if (command == null) return false;
        switch (command) {
            case CURSOR_UP -> first--;
            case CURSOR_DOWN -> first++;
            case CURSOR_PAGE_UP -> first -= height();
            case CURSOR_PAGE_DOWN -> first += height();
            case CURSOR_DOCUMENT_START -> first = 0;
            case CURSOR_DOCUMENT_END -> first = maximum();
            case CURSOR_HOME -> left = 0;
            case CURSOR_LEFT -> left = Math.max(0, left - 4);
            case CURSOR_RIGHT -> left = Math.min(256 * 1024, left + 4);
            default -> { return false; }
        }
        first = Math.max(0, Math.min(first, maximum()));
        return true;
    }

    /** True only for viewport input; chrome and other panes retain their normal routing. */
    boolean pointer(PointerEvent event) {
        if (frame == null) return false;
        if (event.kind() == PointerEvent.Kind.RELEASE && dragging) { dragging = false; return true; }
        boolean onBar = frame.scrollbar().contains(event.column(), event.row());
        if ((onBar && event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT)
            || dragging && (event.kind() == PointerEvent.Kind.DRAG || event.kind() == PointerEvent.Kind.MOVE)) {
            dragging = true;
            int height = frame.scrollbar().height(), half = Math.max(1, height / 2);
            int at = Math.max(0, Math.min(height - 1, event.row() - frame.scrollbar().y()));
            if (at < half) first = half <= 1 ? 0
                : (int) ((long) at * Math.max(0, headCount() - height()) / (half - 1));
            else first = headCount() + 1 + (height - half <= 1 ? Math.max(0, tailCount() - height())
                : (int) ((long) (at - half) * Math.max(0, tailCount() - height()) / (height - half - 1)));
            first = Math.min(first, maximum());
            return true;
        }
        if (!frame.body().contains(event.column(), event.row())) return false;
        switch (event.kind()) {
            case SCROLL_DOWN -> first += 3;
            case SCROLL_UP -> first -= 3;
            case SCROLL_LEFT -> left = Math.max(0, left - 4);
            case SCROLL_RIGHT -> left = Math.min(256 * 1024, left + 4);
            default -> { }
        }
        first = Math.max(0, Math.min(first, maximum()));
        return true;
    }

    boolean cancelPressed(PointerEvent event) {
        return frame != null && event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT
            && frame.cancel().contains(event.column(), event.row());
    }

    static void paint(Canvas canvas, Frame frame, UiStyles.Palette palette, boolean color) {
        CellStyle body = color ? palette.windows().renderBody() : CellStyle.DEFAULT;
        CellStyle gutter = color ? palette.windows().renderGutter() : CellStyle.DEFAULT;
        CellStyle warning = color ? palette.windows().notifyWarning() : CellStyle.DEFAULT;
        canvas.fill(frame.body(), body);
        if (frame.preview() == null) {
            CellText.drawClipped(canvas, frame.body().x(), frame.body().y(), "Подготовка предпросмотра…", body, frame.body().width());
        } else {
            List<String> head = frame.preview().headLines(), tail = frame.preview().tailLines();
            for (int y = 0; y < frame.body().height(); y++) {
                int line = frame.first() + y;
                if (line >= head.size() + 1 + tail.size()) break;
                if (line == head.size()) {
                    CellText.drawClipped(canvas, frame.body().x(), frame.body().y() + y,
                        frame.preview().headTruncated() || frame.preview().tailTruncated()
                            ? "… фрагменты ограничены; середина подготавливается …"
                            : "… середина файла подготавливается …", warning, frame.body().width());
                    continue;
                }
                boolean end = line > head.size();
                int index = end ? line - head.size() - 1 : line;
                String number = Integer.toString(end ? index - tail.size() : index + 1);
                String label = " ".repeat(Math.max(0, frame.gutterWidth() - number.length() - 1)) + number + " ";
                CellText.drawClipped(canvas, frame.body().x(), frame.body().y() + y, label, gutter, frame.gutterWidth());
                String text = (end ? tail : head).get(index);
                int width = Math.max(0, frame.body().width() - frame.gutterWidth());
                String visible = CellText.clip(text, frame.left(), width);
                CellText.drawClipped(canvas, frame.body().x() + frame.gutterWidth(), frame.body().y() + y, visible, body, width);
            }
        }
        if (!frame.scrollbar().isEmpty()) {
            canvas.fill(frame.scrollbar(), gutter);
            for (int y = frame.scrollbar().y(); y < frame.scrollbar().bottomExclusive(); y++)
                canvas.put(frame.scrollbar().x(), y, y == frame.thumbRow() ? "█" : "│", gutter);
        }
    }
}
