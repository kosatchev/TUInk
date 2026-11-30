package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.RepositoryHistory.Commit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;

/** Bounded lane layout over topologically ordered commits. It never reads repository data. */
final class GitHistoryGraph {
    static final int MAX_LANES = 12;
    private static final int NORTH = 1, EAST = 2, SOUTH = 4, WEST = 8;
    record Line(int commitIndex, String text, List<Integer> colors) {
        Line { colors = List.copyOf(colors); }
        boolean connector() { return commitIndex < 0; }
        String displayText() { return UiSymbols.drawing(text); }
    }
    record Layout(List<Line> lines, int width, boolean limited, Line continuation) {
        Layout { lines = List.copyOf(lines); }
    }
    /** The first lane stays next to the text; additional lanes consume the tree indentation first. */
    static Line leftGrowing(Line line, int width, int nominalTextColumn) {
        int textColumn = Math.max(nominalTextColumn, width + 1), left = textColumn - width - 1;
        var text = new StringBuilder(" ".repeat(left)); var colors = new ArrayList<Integer>();
        for (int i = 0; i < left; i++) colors.add(0);
        for (int column = width - 1; column >= 0; column--) {
            char glyph = column < line.text().length() ? line.text().charAt(column) : ' ';
            text.append(switch (glyph) {
                case '╭' -> '╮'; case '╮' -> '╭'; case '╰' -> '╯'; case '╯' -> '╰';
                case '├' -> '┤'; case '┤' -> '├'; case '╴' -> '╶'; case '╶' -> '╴'; default -> glyph;
            });
            colors.add(column < line.colors().size() ? line.colors().get(column) : 0);
        }
        text.append(' '); colors.add(0);
        return new Line(line.commitIndex(), text.toString(), colors);
    }
    static Line metadata(Line node, Commit commit) {
        return new Line(-1, node.text().replace('●', commit.parents().isEmpty() || commit.shallowBoundary() ? ' ' : '│')
            .replace('◇', ' '), node.colors());
    }

    static Layout layout(List<Commit> commits) {
        var lanes = new ArrayList<String>(); var colors = new ArrayList<Integer>();
        var seen = new HashSet<String>(); var lines = new ArrayList<Line>();
        int nextColor = 0, width = 1; boolean limited = false;
        for (int index = 0; index < commits.size(); index++) {
            var commit = commits.get(index);
            if (limited || !seen.add(commit.objectId())) {
                limited = true; lines.add(new Line(index, "● …", List.of(0, 0, 0))); continue;
            }
            int lane = lanes.indexOf(commit.objectId());
            if (lane < 0) {
                lane = free(lanes);
                if (lane == MAX_LANES) { limited = true; lines.add(new Line(index, "● …", List.of(0, 0, 0))); continue; }
                assign(lanes, colors, lane, commit.objectId(), nextColor++);
            }
            int color = colors.get(lane), before = lanes.size();
            boolean[] incoming = new boolean[before];
            char[] node = new char[before * 2 - 1]; Arrays.fill(node, ' ');
            int[] nodeColors = new int[node.length];
            for (int i = 0; i < before; i++) if (lanes.get(i) != null) {
                incoming[i] = true;
                node[i * 2] = '│'; nodeColors[i * 2] = colors.get(i);
            }
            node[lane * 2] = commit.shallowBoundary() ? '◇' : '●';
            lines.add(line(index, node, nodeColors)); width = Math.max(width, node.length);
            lanes.set(lane, null);
            var targets = new ArrayList<Integer>();
            if (!commit.shallowBoundary()) for (String parent : new LinkedHashSet<>(commit.parents())) {
                if (seen.contains(parent)) { limited = true; break; }
                int target = lanes.indexOf(parent);
                if (target < 0) {
                    target = targets.isEmpty() && lanes.get(lane) == null ? lane : free(lanes);
                    if (target == MAX_LANES) { limited = true; break; }
                    assign(lanes, colors, target, parent, targets.isEmpty() ? color : nextColor++);
                }
                targets.add(target);
            }
            if (limited) { lines.add(new Line(-1, "…", List.of(0))); continue; }
            int extent = Math.max(before, lanes.size()) * 2 - 1;
            int[] edges = new int[extent], edgeColors = new int[extent];
            for (int i = 0; i < before; i++) if (i != lane && incoming[i]) {
                edges[i * 2] = NORTH | SOUTH; edgeColors[i * 2] = colors.get(i);
            }
            for (int target : targets) route(edges, edgeColors, lane * 2, target * 2, colors.get(target));
            if (edges[lane * 2] != 0) edgeColors[lane * 2] = color;
            if (Arrays.stream(edges).anyMatch(value -> (value & (EAST | WEST)) != 0)) {
                char[] connector = new char[extent];
                for (int i = 0; i < extent; i++) connector[i] = glyph(edges[i]);
                lines.add(line(-1, connector, edgeColors)); width = Math.max(width, extent);
            }
            while (!lanes.isEmpty() && lanes.getLast() == null) {
                lanes.removeLast(); colors.removeLast();
            }
        }
        char[] tail = new char[Math.max(0, lanes.size() * 2 - 1)]; Arrays.fill(tail, ' ');
        int[] tailColors = new int[tail.length];
        for (int i = 0; i < lanes.size(); i++) if (lanes.get(i) != null) {
            tail[i * 2] = '│'; tailColors[i * 2] = colors.get(i);
        }
        var continuation = limited ? new Line(-1, "…", List.of(0)) : line(-1, tail, tailColors);
        return new Layout(lines, Math.max(width, limited ? 3 : 1), limited, continuation);
    }

    private static int free(List<String> lanes) {
        int empty = lanes.indexOf(null); return empty < 0 ? lanes.size() : empty;
    }
    private static void assign(ArrayList<String> lanes, ArrayList<Integer> colors, int index, String oid, int color) {
        if (index == lanes.size()) { lanes.add(oid); colors.add(color); }
        else { lanes.set(index, oid); colors.set(index, color); }
    }
    private static Line line(int index, char[] text, int[] colors) {
        return new Line(index, new String(text), Arrays.stream(colors).boxed().toList());
    }
    private static void route(int[] edges, int[] colors, int from, int to, int color) {
        edges[from] |= NORTH; colors[from] = color;
        edges[to] |= SOUTH; colors[to] = color;
        if (from == to) return;
        int step = from < to ? 1 : -1, forward = step > 0 ? EAST : WEST, backward = step > 0 ? WEST : EAST;
        edges[from] |= forward; edges[to] |= backward;
        for (int at = from + step; at != to; at += step) { edges[at] |= EAST | WEST; colors[at] = color; }
    }
    private static char glyph(int edges) {
        return switch (edges) {
            case NORTH | SOUTH -> '│'; case EAST | WEST -> '─';
            case NORTH | EAST -> '╰'; case NORTH | WEST -> '╯';
            case SOUTH | EAST -> '╭'; case SOUTH | WEST -> '╮';
            case NORTH | SOUTH | EAST -> '├'; case NORTH | SOUTH | WEST -> '┤';
            case NORTH | EAST | WEST -> '┴'; case SOUTH | EAST | WEST -> '┬';
            case NORTH | SOUTH | EAST | WEST -> '╳';
            case NORTH -> '╵'; case SOUTH -> '╷'; case EAST -> '╶'; case WEST -> '╴';
            default -> ' ';
        };
    }
}
