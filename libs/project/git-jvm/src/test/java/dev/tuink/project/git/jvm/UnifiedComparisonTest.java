package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.editor.diff.TextComparison.Row;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryComparison.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class UnifiedComparisonTest {
    @Test void displayedLineCoordinatesAndMappedSourceTextStayFaithfulAcrossInsertionsAndDeletions() throws Exception {
        var random = new Random(71);
        for (int attempt = 0; attempt < 120; attempt++) {
            var before = IntStream.range(0, 16).mapToObj(i -> "line " + i + "\n").toList();
            var after = new java.util.ArrayList<>(before);
            for (int i = 0; i < 5; i++) {
                int at = random.nextInt(after.size());
                if (random.nextBoolean()) after.remove(at); else after.add(at, "insert " + attempt + ":" + i + "\n");
            }
            var disk = new java.util.ArrayList<>(after); disk.addFirst("disk prefix\n");
            var source = new Source("file:///repo/f", "a".repeat(64), 100, disk.stream().map(dev.tuink.diff.jgit.UnifiedTextDiff::plain).toList());
            var result = UnifiedComparison.build(request(), new Version("", "", "a".repeat(64), 100), before, after, source, disk, () -> false);
            for (var row : result.rows()) {
                if (row.before() >= 0) assertEquals(dev.tuink.diff.jgit.UnifiedTextDiff.plain(before.get(row.before())), row.text());
                if (row.after() >= 0) assertEquals(dev.tuink.diff.jgit.UnifiedTextDiff.plain(after.get(row.after())), row.text());
                if (row.after() >= 0 && row.sourceLine() >= 0) assertEquals(row.text(), source.lines().get(row.sourceLine()));
            }
        }
    }
    @Test void separatedChangesProduceSeparateHunksAndBoundedFallbackRemainsExplicit() throws Exception {
        var before = IntStream.range(0, 30).mapToObj(i -> "old " + i + "\n").toList();
        var after = new java.util.ArrayList<>(before); after.set(1, "changed first\n"); after.set(26, "changed last\n");
        var result = UnifiedComparison.build(request(), new Version("", "", "", -1), before, after, null, List.of(), () -> false);
        assertEquals(2, result.hunks().size());
        var a = IntStream.range(0, 2000).mapToObj(i -> "before " + i + "\n").toList();
        var b = IntStream.range(0, 2000).mapToObj(i -> "after " + i + "\n").toList();
        var limited = UnifiedComparison.build(request(), new Version("", "", "", -1), a, b, null, List.of(), () -> false);
        assertTrue(limited.detailLimited()); assertEquals(2000, limited.rows().stream().filter(row -> row.marker() == '+').count());
        assertThrows(InterruptedException.class, () -> UnifiedComparison.build(request(), result.version(), a, b, null, List.of(), () -> true));
    }
    @Test void codeBackslashesRemainLiteralAndTerminalControlBytesAreRenderedSafely() {
        var row = new Row('+', -1, 0, 0, "path\\name\t\u001b[31m");
        assertTrue(row.label().contains("path\\name\\t\\u001b[31m"));
        assertFalse(row.label().contains("path\\\\name")); assertFalse(row.label().contains("\u001b"));
    }
    private static Request request() {
        return new Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.UNBORN, "main", "", "", 0, 0),
            new RepositorySnapshot.Entry(new GitPath("f".getBytes(StandardCharsets.UTF_8)), null,
                RepositorySnapshot.Change.ADDED, RepositorySnapshot.Change.MODIFIED, false, RepositorySnapshot.Submodule.NONE), Kind.STAGED);
    }
}
