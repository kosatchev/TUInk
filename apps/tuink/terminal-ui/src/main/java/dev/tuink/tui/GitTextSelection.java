package dev.tuink.tui;

import dev.tuiframe.input.KeyStroke;
import dev.tuink.core.ClipboardText;
import dev.tuiframe.surface.TextSurfaceInteraction;
import dev.tuiframe.surface.ReadOnlyTextSurface.Position;

/** Per-presentation selection. Source coordinates and all navigation belong to the shared text surface. */
final class GitTextSelection {
    final GitTextTab owner;
    final GitTextContent content;
    Position anchor = new Position(0, 0), caret = anchor;
    private int preferredColumn = -1;
    private final dev.tuiframe.surface.WordSelection<Position> words = new dev.tuiframe.surface.WordSelection<>(Position::compareTo);
    boolean wordGesture() { return words.active(); }
    void finishWordGesture() { words.clear(); }
    void word(Position position, boolean extend) {
        var word = extend ? words.locate(position, content.surface::wordAt) : content.surface.wordAt(position);
        var range = extend ? words.extend(word) : words.begin(word);
        anchor = range.anchor(); caret = range.caret(); preferredColumn = -1;
    }

    GitTextSelection(GitTextTab owner, GitTextContent content) { this.owner = owner; this.content = content; }
    boolean valid() { return owner.valid(content) && content.size() > 0; }
    boolean range() { return !anchor.equals(caret); }
    String text(int line) { return content.text(line); }
    int sourceLine(int row) { return owner.textLine(content, row); }
    int row(Position position) { return owner.textRow(content, position.line()); }
    void all() { anchor = new Position(0, 0); caret = new Position(content.size() - 1, text(content.size() - 1).length()); preferredColumn = -1; }
    void select(Position target, boolean extend) {
        words.clear();
        caret = content.surface.boundary(target, false);
        if (!extend) anchor = caret;
        preferredColumn = -1;
    }
    void match(int line, int start, int end) {
        anchor = content.surface.boundary(new Position(line, start), false);
        caret = content.surface.boundary(new Position(line, end), true);
        preferredColumn = -1;
    }
    void point(int row, int column, int horizontal, boolean extend) {
        select(position(row, column, horizontal), extend);
    }
    Position position(int row, int column, int horizontal) {
        int line = sourceLine(row);
        if (line < 0) {
            int direction = row < row(caret) ? -1 : 1;
            for (int i = row; i >= 0 && i < owner.rowCount(); i += direction) {
                line = sourceLine(i); if (line >= 0) break;
                if (!owner.sameFile(content, i)) break;
            }
            if (line < 0) line = direction < 0 ? 0 : content.size() - 1;
        }
        var pane = owner.textPane(content);
        int cell = (int) Math.min(Integer.MAX_VALUE, (long) horizontal + Math.max(0, Math.min(column, pane.rightExclusive()) - pane.x()));
        return content.surface.positionAt(new TextSurfaceInteraction.Visual(line, cell));
    }
    void key(KeyStroke key, int page) {
        words.clear();
        boolean extend = key.modifiers().contains(KeyStroke.Modifier.SHIFT);
        boolean control = key.modifiers().contains(KeyStroke.Modifier.CTRL);
        var move = switch (key.key()) {
            case ARROW_LEFT -> TextSurfaceInteraction.Move.LEFT;
            case ARROW_RIGHT -> TextSurfaceInteraction.Move.RIGHT;
            case ARROW_UP -> TextSurfaceInteraction.Move.UP;
            case ARROW_DOWN -> TextSurfaceInteraction.Move.DOWN;
            case PAGE_UP -> TextSurfaceInteraction.Move.PAGE_UP;
            case PAGE_DOWN -> TextSurfaceInteraction.Move.PAGE_DOWN;
            case HOME -> control ? TextSurfaceInteraction.Move.START : TextSurfaceInteraction.Move.HOME;
            case END -> control ? TextSurfaceInteraction.Move.DOCUMENT_END : TextSurfaceInteraction.Move.END;
            default -> null;
        };
        if (move == null) return;
        if (!extend && range() && (move == TextSurfaceInteraction.Move.LEFT || move == TextSurfaceInteraction.Move.RIGHT)) {
            select(move == TextSurfaceInteraction.Move.LEFT ? start() : end(), false); return;
        }
        var surface = content.surface;
        var before = surface.visualPosition(caret);
        var movement = TextSurfaceInteraction.move(surface, before, move, page, preferredColumn);
        preferredColumn = movement.preferredColumn();
        caret = TextSurfaceInteraction.target(surface, surface, movement.visual(), extend,
            TextSurfaceInteraction.compare(movement.visual(), before) >= 0);
        if (!extend) anchor = caret;
    }
    Position start() { return anchor.compareTo(caret) <= 0 ? anchor : caret; }
    Position end() { return anchor.compareTo(caret) <= 0 ? caret : anchor; }
    int[] range(int row) {
        int line = sourceLine(row); if (line < 0) return null;
        Position start = start(), end = end();
        if (line < start.line() || line > end.line()) return null;
        return new int[] {line == start.line() ? start.offset() : 0, line == end.line() ? end.offset() : text(line).length()};
    }
    String copied() {
        if (!range()) return text(caret.line());
        Position start = start(), end = end();
        return ClipboardText.copyLines(this::text, content::separator, start.line(), start.offset(), end.line(), end.offset());
    }
}
