package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryFileHistory.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class FileHistoryPanelTest {
    private static final String VERSION = "f".repeat(64);
    private static String oid(int n) { return "%040x".formatted(n); }
    private static Target target(String file) {
        return new Target(new RepositoryBranches.Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", oid(9), "", 0, 0)), new GitPath(file.getBytes(StandardCharsets.UTF_8)));
    }
    private static Page page(PageRequest request, RepositoryHistory.Commit... commits) {
        var change = new RepositoryBranches.Change(RepositoryBranches.ChangeKind.MODIFIED, request.target().path(), request.target().path(), "100644", "100644", oid(1), oid(2));
        return new Page(request, java.util.Arrays.stream(commits).map(c -> new Entry(c, change)).toList(), false, VERSION);
    }
    @Test void latePagesFromAnotherFileCannotReplaceOrFinishTheActiveRead() {
        var panel = new FileHistoryPanel(); panel.context(Path.of("/repo/one.txt")); panel.target(target("one.txt"));
        var old = panel.takeRequest();
        panel.context(Path.of("/repo/two.txt")); panel.target(target("two.txt")); var current = panel.takeRequest();
        var commit = new RepositoryHistory.Commit(oid(3), List.of(), "Author", "Date", "Current");
        panel.accept(page(old, commit)); assertEquals(0, panel.loaded()); assertTrue(panel.reading());
        panel.accept(page(current, commit)); assertEquals(1, panel.loaded()); assertFalse(panel.reading());
        assertEquals("two.txt", panel.rows().getFirst().entry().target().path().label());
    }
    @Test void omittedAncestorsAreDottedAndDoNotBecomeFalseParentEdges() {
        var panel = new FileHistoryPanel(); panel.context(Path.of("/repo/file.txt")); panel.target(target("file.txt"));
        var newest = new RepositoryHistory.Commit(oid(5), List.of(oid(4)), "Author", "Date", "Newest");
        var oldest = new RepositoryHistory.Commit(oid(2), List.of(), "Author", "Date", "Oldest");
        panel.accept(page(panel.takeRequest(), newest, oldest));
        assertTrue(panel.rows().get(1).ink().text().contains("⋮"));
        assertFalse(panel.rows().get(1).ink().text().contains("│"));
    }
}
