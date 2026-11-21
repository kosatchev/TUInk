package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryHistory.Commit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class GitHistoryGraphTest {
    @Test void thePaletteUsesItsIndentationBeforeMovingTheWholeTextColumn() {
        for (int lanes : new int[]{1, 2, 3, 4}) {
            var commits = new ArrayList<Commit>();
            commits.add(commit(100, java.util.stream.IntStream.rangeClosed(1, lanes).toArray()));
            for (int i = 1; i <= lanes; i++) commits.add(commit(i));
            var graph = GitHistoryGraph.layout(commits);
            int textColumn = lanes <= 3 ? 6 : 8;
            for (var line : graph.lines()) {
                var mirrored = GitHistoryGraph.leftGrowing(line, graph.width(), 6);
                assertEquals(textColumn, mirrored.text().length());
                assertEquals(textColumn, mirrored.colors().size());
            }
            var first = GitHistoryGraph.leftGrowing(graph.lines().getFirst(), graph.width(), 6);
            assertEquals(textColumn - 2, first.text().indexOf('●'));
        }
    }
    @Test void mirroredForksJoinTheSameParentsAndMetadataStopsAtRoots() {
        var graph = GitHistoryGraph.layout(List.of(commit(4, 2, 3), commit(2, 1), commit(3, 1), commit(1)));
        assertEquals("  ╭─┤ ", GitHistoryGraph.leftGrowing(graph.lines().get(1), graph.width(), 6).text());
        var root = graph.lines().getLast();
        assertFalse(GitHistoryGraph.metadata(root, commit(1)).text().contains("│"));
        assertTrue(GitHistoryGraph.metadata(graph.lines().getFirst(), commit(4, 2, 3)).text().contains("│"));
    }
    private static String oid(int value) { return "%040x".formatted(value); }
    private static Commit commit(int value, int... parents) {
        return new Commit(oid(value), java.util.Arrays.stream(parents).mapToObj(GitHistoryGraphTest::oid).toList(), "Author", "Date", "Subject " + value);
    }
    @Test void linearHistoryKeepsOneLaneAndStopsAtTheActualRoot() {
        var graph = GitHistoryGraph.layout(List.of(commit(3, 2), commit(2, 1), commit(1)));
        assertEquals(List.of("●", "●", "●"), graph.lines().stream().map(GitHistoryGraph.Line::text).toList());
        assertEquals(List.of(0, 1, 2), graph.lines().stream().filter(line -> !line.connector()).map(GitHistoryGraph.Line::commitIndex).toList());
        assertFalse(graph.limited()); assertEquals(1, graph.width());
    }
    @Test void mergeAndSharedAncestorHaveDistinctLanesAndARealJoin() {
        var graph = GitHistoryGraph.layout(List.of(commit(4, 2, 3), commit(2, 1), commit(3, 1), commit(1)));
        assertEquals(List.of("●", "├─╮", "● │", "│ ●", "├─╯", "●"), graph.lines().stream().map(GitHistoryGraph.Line::text).toList());
        var right = graph.lines().get(3); assertNotEquals(right.colors().get(0), right.colors().get(2));
        assertFalse(graph.limited()); assertEquals(3, graph.width());
    }
    @Test void unloadedParentsContinueAndAppendingPagesDoesNotChangeTheExistingTracks() {
        var first = List.of(commit(4, 2, 3), commit(2, 1));
        var partial = GitHistoryGraph.layout(first);
        var complete = GitHistoryGraph.layout(List.of(first.get(0), first.get(1), commit(3, 1), commit(1)));
        assertEquals(partial.lines(), complete.lines().subList(0, partial.lines().size()));
        assertEquals("│ │", partial.continuation().text());
    }
    @Test void aShallowBoundaryEndsWithAnExplicitDiamondRatherThanAnInventedParent() {
        var shallow = new Commit(oid(2), List.of(oid(1)), "A", "D", "S", true);
        var graph = GitHistoryGraph.layout(List.of(shallow));
        assertEquals(List.of("◇"), graph.lines().stream().map(GitHistoryGraph.Line::text).toList());
        assertFalse(graph.limited());
    }
    @Test void octopusAndIndependentRootsDoNotReuseAnOccupiedLane() {
        var graph = GitHistoryGraph.layout(List.of(commit(5, 2, 3, 4), commit(2, 1), commit(3, 1), commit(4, 1), commit(1), commit(6)));
        assertFalse(graph.limited()); assertEquals(6, graph.lines().stream().filter(line -> !line.connector()).count());
        assertEquals("●", graph.lines().getLast().text());
        assertTrue(graph.lines().stream().anyMatch(line -> line.text().contains("┬")));
    }
    @Test void excessiveParallelismAndMalformedOrderingAreExplicitlyBounded() {
        var commits = new ArrayList<Commit>();
        commits.add(commit(100, java.util.stream.IntStream.range(1, GitHistoryGraph.MAX_LANES + 2).toArray()));
        for (int i = 1; i <= GitHistoryGraph.MAX_LANES + 1; i++) commits.add(commit(i));
        var limited = GitHistoryGraph.layout(commits);
        assertTrue(limited.limited());
        assertEquals(commits.size(), limited.lines().stream().filter(line -> !line.connector()).count());
        assertTrue(limited.lines().stream().allMatch(line -> line.text().length() <= GitHistoryGraph.MAX_LANES * 2));
        assertTrue(GitHistoryGraph.layout(List.of(commit(1), commit(2, 1))).limited());
    }
}
