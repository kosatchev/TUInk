package dev.tuiframe.widget;

import dev.tuiframe.geometry.Rect;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Main actions end at the right corner (dismiss last); secondary actions start at the left.
 * Returned rectangles follow secondary, then primary input order. Empty bounds never admit input.
 * Consumers retain their semantic actions and focus scopes. */
public final class DialogActions {
    private DialogActions() {}

    public static List<Rect> layout(Rect dialog, List<Button> primary) {
        return layout(dialog, List.of(), primary);
    }

    public static List<Rect> layout(Rect dialog, List<Button> secondary, List<Button> primary) {
        Objects.requireNonNull(dialog);
        var extra = List.copyOf(secondary); var main = List.copyOf(primary);
        var result = new ArrayList<Rect>(Collections.nCopies(extra.size() + main.size(), new Rect(dialog.x(), dialog.y(), 0, 0)));
        if (dialog.width() < 3 || dialog.height() < 2) return List.copyOf(result);
        int left = dialog.x() + 1, right = dialog.rightExclusive() - 1;
        int bottom = dialog.bottomExclusive() - 1, y = bottom, x = right;
        // Keep the whole main group on the border whenever it fits. Otherwise dismiss stays there.
        for (int i = main.size() - 1; i >= 0; i--) {
            int width = main.get(i).width();
            if (width > right - left) continue;
            if (x - width < left) { y--; x = right; }
            if (y > dialog.y()) result.set(extra.size() + i, new Rect(x - width, y, width, 1));
            x -= width + 2;
        }
        long extraWidth = extra.stream().mapToLong(Button::width).sum() + Math.max(0, 2L * (extra.size() - 1));
        boolean sharesBorder = y == bottom && extraWidth <= (main.isEmpty() ? right - left : x - left);
        var rows = new ArrayList<List<Integer>>();
        int used = 0;
        for (int i = 0; i < extra.size(); i++) {
            int width = extra.get(i).width();
            if (width > right - left) continue;
            if (rows.isEmpty() || (long) used + 2 + width > right - left) { rows.add(new ArrayList<>()); used = 0; }
            rows.get(rows.size() - 1).add(i); used += (used == 0 ? 0 : 2) + width;
        }
        int row = sharesBorder ? bottom : y - rows.size();
        for (var indices : rows) {
            int col = left;
            for (int i : indices) {
                int width = extra.get(i).width();
                if (row > dialog.y()) result.set(i, new Rect(col, row, width, 1));
                col += width + 2;
            }
            row++;
        }
        return List.copyOf(result);
    }
}
