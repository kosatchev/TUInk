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
        assertTrue(panel.rows().contains("▾ Staged (1)")); assertTrue(panel.rows().contains("▾ Unstaged (1)"));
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
    @Test void refreshKeepsTheSelectedPathAndScrollAndStageFollowsItIntoTheOtherGroup() {
        var panel = new GitPanel();
        var entries = java.util.stream.IntStream.range(0, 45).mapToObj(index -> new Entry(
            new GitPath(("file-%02d.txt".formatted(index)).getBytes(StandardCharsets.UTF_8)), null,
            Change.NONE, Change.MODIFIED, false, Submodule.NONE)).toList();
        panel.adopt(observation(new RepositoryService.Ready(snapshot(entries, false))), Set.of());
        var bounds = new dev.tuiframe.geometry.Rect(0, 0, 30, 10);
        var focus = new dev.tuiframe.widget.FocusContext(true, true, dev.tuiframe.widget.FocusSpace.root(bounds));
        for (int i = 0; i < 34; i++) panel.place(bounds, true, true).handle(
            dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ARROW_DOWN), focus);
        var selected = panel.selection().request().entry().path(); int first = panel.firstVisible();
        assertTrue(first > 0);
        panel.adopt(observation(new RepositoryService.Ready(snapshot(entries, false))), Set.of("file:///repo/dirty.txt"));
        panel.place(bounds, true, true);
        assertEquals(selected, panel.selection().request().entry().path());
        assertEquals(first + 3, panel.firstVisible(), "Adding Unsaved moves the anchor past its count, header and file row");
        var staged = entries.stream().map(entry -> entry.path().equals(selected) ? new Entry(entry.path(), null,
            Change.MODIFIED, Change.NONE, false, Submodule.NONE) : entry).toList();
        panel.adopt(observation(new RepositoryService.Ready(snapshot(staged, false))), Set.of("file:///repo/dirty.txt"));
        panel.place(bounds, true, true);
        assertEquals(selected, panel.selection().request().entry().path());
        assertEquals(dev.tuink.project.git.RepositoryComparison.Kind.STAGED, panel.selection().request().kind());
        assertTrue(panel.firstVisible() < 5, "The newly staged path must remain visible");
    }
    @Test void headersCollapseAndBothSpaceRepresentationsOperateOnThePinnedFileOnly() {
        var panel=new GitPanel();
        var entry=new Entry(new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),null,Change.MODIFIED,Change.MODIFIED,false,Submodule.NONE);
        var opens=new java.util.ArrayList<GitPanel.Selection>(); panel.onIndex(opens::add);
        panel.adopt(observation(new RepositoryService.Ready(snapshot(List.of(entry),false))),Set.of("file:///repo/dirty.txt"));
        var bounds=new dev.tuiframe.geometry.Rect(0,0,60,20);
        var focus=new dev.tuiframe.widget.FocusContext(true,true,dev.tuiframe.widget.FocusSpace.root(bounds));
        // Move to Staged header, collapse it, and retain its identity across a status refresh.
        panel.place(bounds,true,true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.HOME),focus);
        for(int i=0;i<5;i++)panel.place(bounds,true,true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ARROW_DOWN),focus);
        panel.place(bounds,true,true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ENTER),focus);
        assertTrue(panel.rows().contains("▸ Staged (1)"));
        panel.adopt(observation(new RepositoryService.Ready(snapshot(List.of(entry),false))),Set.of("file:///repo/dirty.txt"));
        assertTrue(panel.rows().contains("▸ Staged (1)"));
        panel.place(bounds,true,true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ENTER),focus);
        panel.place(bounds,true,true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ARROW_DOWN),focus);
        panel.place(bounds,true,true).handle(new dev.tuiframe.input.TextInput(" "),focus);
        panel.place(bounds,true,true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.SPACE),focus);
        assertEquals(2,opens.size());assertEquals(dev.tuink.project.git.RepositoryComparison.Kind.STAGED,opens.get(0).request().kind());
        assertEquals(opens.get(0),opens.get(1));
    }
    private static RepositoryCoordinator.Observation observation(RepositoryService.Result result) {
        return new RepositoryCoordinator.Observation("file:///repo/", 1, false, result, 1);
    }
    private static RepositorySnapshot snapshot(List<Entry> entries, boolean truncated) {
        return new RepositorySnapshot(new Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new Head(HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0), entries, truncated);
    }
}
