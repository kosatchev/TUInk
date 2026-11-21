package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySnapshot.*;
import dev.tuink.workbench.git.RepositoryCoordinator;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitTreeDecorationsTest {
    @TempDir Path directory;
    private RepositorySnapshot snapshot(List<Entry> entries, boolean truncated) {
        String root = directory.toUri().toString();
        return new RepositorySnapshot(new Location(root, root + ".git/", root + ".git/"),
            new Head(HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0), entries, truncated, root);
    }
    private RepositoryCoordinator.Observation observation(RepositoryService.Result result, boolean refreshing, long generation) {
        return new RepositoryCoordinator.Observation(directory.toUri().toString(), generation, refreshing, result, 1);
    }
    private static GitPath path(String name) { return new GitPath(name.getBytes(StandardCharsets.UTF_8)); }
    private static Entry entry(String name, Change index, Change disk) { return new Entry(path(name), null, index, disk, false, Submodule.NONE); }
    @Test void twoSavedSidesAndAncestorSummariesIncludeDeletesBothRenameEndsAndConflicts() {
        var tree = new GitTreeDecorations();
        var snapshot = snapshot(List.of(entry("both", Change.MODIFIED, Change.MODIFIED), entry("added", Change.ADDED, Change.NONE),
            entry("gone/deleted", Change.NONE, Change.DELETED), entry("new", Change.NONE, Change.UNTRACKED),
            new Entry(path("to/renamed"), path("from/original"), Change.RENAMED, Change.NONE, false, Submodule.NONE),
            new Entry(path("conflict"), null, Change.ADDED, Change.ADDED, true, Submodule.NONE)), false);
        tree.adopt(observation(new RepositoryService.Ready(snapshot), false, 1));
        assertEquals("[MM]", tree.rows().get(directory.resolve("both")).badge());
        assertEquals("[A.]", tree.rows().get(directory.resolve("added")).badge());
        assertEquals("[??]", tree.rows().get(directory.resolve("new")).badge());
        assertEquals("[!!]", tree.rows().get(directory.resolve("conflict")).badge());
        assertEquals("[D]", tree.rows().get(directory.resolve("gone")).badge());
        assertEquals("[R]", tree.rows().get(directory.resolve("from")).badge());
        assertEquals("[R]", tree.rows().get(directory.resolve("to")).badge());
        assertTrue(tree.rows().get(directory).badge().contains("D"));
        assertThrows(UnsupportedOperationException.class, () -> tree.rows().clear());
    }
    @Test void refreshingKeepsExplicitPreviousMarksAndFailedOrReplacedContextsClearThem() {
        var tree = new GitTreeDecorations(); var ready = new RepositoryService.Ready(snapshot(List.of(entry("file", Change.NONE, Change.MODIFIED)), false));
        tree.adopt(observation(ready, false, 1)); var previous = tree.rows();
        tree.adopt(observation(ready, true, 1)); assertSame(previous, tree.rows()); assertTrue(tree.header().contains("refreshing"));
        assertTrue(tree.notice().contains("previous marks"));
        tree.adopt(observation(new RepositoryService.Failure(RepositoryService.Problem.MISSING_GIT, "missing"), false, 1));
        assertTrue(tree.rows().isEmpty()); assertTrue(tree.header().contains("error"));
        tree.adopt(observation(ready, false, 1)); tree.adopt(observation(null, true, 2));
        assertTrue(tree.rows().isEmpty()); assertTrue(tree.header().contains("loading"));
        tree.adopt(observation(new RepositoryService.NotRepository(), false, 2)); assertTrue(tree.rows().isEmpty());
        tree.clear(); assertTrue(tree.rows().isEmpty()); assertEquals("", tree.header());
    }
    @Test void partialOrBoundedResultsNeverLookLikeACompleteCleanTree() {
        var tree = new GitTreeDecorations(3);
        tree.adopt(observation(new RepositoryService.Ready(snapshot(List.of(entry("a/b/c/file", Change.NONE, Change.MODIFIED)), false)), false, 1));
        assertTrue(tree.rows().size() <= 3); assertTrue(tree.header().contains("partial")); assertTrue(tree.rows().get(directory).badge().contains("…"));
        tree.adopt(observation(new RepositoryService.Ready(snapshot(List.of(), true)), false, 1));
        assertTrue(tree.header().contains("partial")); assertEquals("[…]", tree.rows().get(directory).badge());
        tree.adopt(observation(new RepositoryService.Ready(snapshot(List.of(), false)), false, 1));
        assertEquals("", tree.header()); assertTrue(tree.rows().isEmpty());
    }
    @Test void nativeByteNamesWithIdenticalDisplayLabelsKeepDifferentDecorations() {
        var first = new GitPath(new byte[]{'b', (byte)0xff}); var second = new GitPath(new byte[]{'b', (byte)0xfe});
        assertEquals(first.label(), second.label());
        var tree = new GitTreeDecorations(); tree.adopt(observation(new RepositoryService.Ready(snapshot(List.of(
            new Entry(first, null, Change.MODIFIED, Change.NONE, false, Submodule.NONE),
            new Entry(second, null, Change.NONE, Change.MODIFIED, false, Submodule.NONE)), false)), false, 1));
        Path a = GitTreeDecorations.resolve(directory.toUri().toASCIIString(), first), b = GitTreeDecorations.resolve(directory.toUri().toASCIIString(), second);
        assertNotEquals(a, b); assertEquals("[M.]", tree.rows().get(a).badge()); assertEquals("[.M]", tree.rows().get(b).badge());
    }
    @Test void nestedPhysicalRootsMapOntoLexicalAliasesAndExcludeSiblingChanges() {
        var snapshot = snapshot(List.of(entry("nested/inside", Change.NONE, Change.MODIFIED), entry("outside", Change.ADDED, Change.NONE)), false);
        var nested = new RepositorySnapshot(snapshot.location(), snapshot.head(), snapshot.entries(), false, directory.resolve("nested").toUri().toString());
        Path alias = directory.resolve("alias"); var tree = new GitTreeDecorations();
        tree.adopt(new RepositoryCoordinator.Observation(alias.toUri().toString(), 1, false, new RepositoryService.Ready(nested), 1));
        assertEquals("[.M]", tree.rows().get(alias.resolve("inside")).badge()); assertEquals("[M]", tree.rows().get(alias).badge());
        assertFalse(tree.rows().containsKey(alias.resolve("outside"))); assertFalse(tree.rows().containsKey(directory.resolve("outside")));
    }
    @Test void aStagedDeletionAndRecreatedUntrackedPathCombineWithoutLosingEitherSide() {
        var tree = new GitTreeDecorations(); tree.adopt(observation(new RepositoryService.Ready(snapshot(List.of(
            entry("recreated", Change.DELETED, Change.NONE), entry("recreated", Change.NONE, Change.UNTRACKED)), false)), false, 1));
        assertEquals("[D?]", tree.rows().get(directory.resolve("recreated")).badge());
    }
}
