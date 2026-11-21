package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositorySnapshot.*;
import dev.tuink.workbench.git.RepositoryCoordinator;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GitPanelTest {
    @Test void onePathMayAppearInBothGroupsWhileAnUnsavedBufferDoesNotBecomeAGitChange() {
        var panel = new GitPanel();
        var entry = new Entry(new GitPath("both.md".getBytes(StandardCharsets.UTF_8)), null, Change.MODIFIED, Change.MODIFIED, false, Submodule.NONE);
        var snapshot = snapshot(List.of(entry), false);
        panel.adopt(observation(new RepositoryService.Ready(snapshot)), Set.of("file:///repo/both.md"));
        assertTrue(panel.rows().contains("Staged (1)")); assertTrue(panel.rows().contains("Unstaged (1)"));
        assertEquals(2, panel.rows().stream().filter(row -> row.contains("both.md [unsaved buffer]")).count());
        assertTrue(panel.rows().contains("Unsaved buffers: 1 · separate from disk"));
        panel.adopt(observation(new RepositoryService.Ready(snapshot(List.of(), false))), Set.of("file:///repo/both.md"));
        assertTrue(panel.rows().contains("Working tree clean"));
        assertTrue(panel.rows().stream().anyMatch(row -> row.startsWith("Unsaved buffers: 1")));
    }
    @Test void missingTruncatedAndFailedStatusAreNeverLabelledClean() {
        var panel = new GitPanel();
        for (var result : List.of(new RepositoryService.NotRepository(),
            new RepositoryService.Failure(RepositoryService.Problem.MISSING_GIT, "Install Git"),
            new RepositoryService.Ready(snapshot(List.of(), true)))) {
            panel.adopt(observation(result), Set.of()); assertFalse(panel.rows().contains("Working tree clean"));
        }
    }
    private static RepositoryCoordinator.Observation observation(RepositoryService.Result result) {
        return new RepositoryCoordinator.Observation("file:///repo/", 1, false, result, 1);
    }
    private static RepositorySnapshot snapshot(List<Entry> entries, boolean truncated) {
        return new RepositorySnapshot(new Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new Head(HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0), entries, truncated);
    }
}
