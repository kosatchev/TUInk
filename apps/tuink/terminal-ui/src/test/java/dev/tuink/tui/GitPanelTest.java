package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.FocusContext;
import dev.tuiframe.widget.FocusSpace;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryComparison;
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
    @Test void rawNamesKeepTheirUnsavedMarkerSeparateFromTheLiteralReplacementCharacter() {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar == '/');
        var panel = new GitPanel();
        var raw = new Entry(new GitPath(new byte[]{'r', 'a', 'w', '-', (byte) 0xff}), null,
            Change.NONE, Change.MODIFIED, false, Submodule.NONE);
        var replacement = new Entry(new GitPath("raw-\ufffd".getBytes(StandardCharsets.UTF_8)), null,
            Change.NONE, Change.MODIFIED, false, Submodule.NONE);
        panel.adopt(observation(new RepositoryService.Ready(snapshot(List.of(raw, replacement), false))), Set.of("file:///repo/raw-%FF"));
        assertEquals(1, panel.rows().stream().filter(row -> row.contains("[unsaved buffer]")).count());
        panel.adopt(observation(new RepositoryService.Ready(snapshot(List.of(replacement), false))), Set.of("file:///repo/raw-%FF"));
        assertTrue(panel.rows().stream().noneMatch(row -> row.contains("[unsaved buffer]")));
    }

    @Test void missingTruncatedAndFailedStatusAreNeverLabelledClean() {
        var panel = new GitPanel();
        for (var result : List.of(new RepositoryService.NotRepository(),
            new RepositoryService.Failure(RepositoryService.Problem.MISSING_GIT, "Install Git"),
            new RepositoryService.Ready(snapshot(List.of(), true)))) {
            panel.adopt(observation(result), Set.of()); assertFalse(panel.rows().contains("Working tree clean"));
        }
    }
    @Test void firstChangeIsSelectedAfterLoadingOrDisplayingACleanRepository() {
        var panel = new GitPanel();
        var result = changes();
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, true, null, 0), Set.of());
        panel.place(new Rect(0, 0, 60, 20), true, true);
        panel.adopt(observation(result), Set.of());
        assertEquals("Staged · code.txt", panel.selectionStatus());

        press(panel, KeyStroke.Key.HOME);
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 2, false, result, 2), Set.of());
        assertEquals("Staged · code.txt", panel.selectionStatus());
        assertEquals(2, panel.selection().generation());

        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 2, false,
            new RepositoryService.Ready(snapshot(List.of(), false)), 3), Set.of());
        panel.place(new Rect(0, 0, 60, 20), true, true);
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 2, false, result, 4), Set.of());
        assertEquals("Staged · code.txt", panel.selectionStatus());
    }

    @Test void homeOnACleanRepositoryKeepsTheUsersChoiceWhenChangesArrive() {
        var panel = new GitPanel();
        panel.adopt(observation(new RepositoryService.Ready(snapshot(List.of(), false))), Set.of());
        press(panel, KeyStroke.Key.HOME);
        panel.adopt(observation(changes()), Set.of());
        assertNull(panel.selection());
        press(panel, KeyStroke.Key.ARROW_DOWN);
        press(panel, KeyStroke.Key.ARROW_DOWN);
        press(panel, KeyStroke.Key.ENTER);
        assertTrue(panel.rows().contains("▸ Staged (1)"));
    }

    @Test void refreshKeepsTheSelectedStatusVisibleInAOneLinePanel() {
        var panel = new GitPanel();
        var result = changes();
        var bounds = new Rect(0, 0, 60, 1);
        panel.adopt(observation(result), Set.of());
        press(panel, KeyStroke.Key.HOME);
        panel.place(bounds, true, true);
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, true, result, 2), Set.of());
        panel.place(bounds, true, true);
        assertTrue(panel.rows().get(panel.firstVisible()).startsWith("Repository:"));
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, false, result, 3), Set.of());
        panel.place(bounds, true, true);
        assertTrue(panel.rows().get(panel.firstVisible()).startsWith("Repository:"));
    }

    @Test void refreshBetweenHomeAndDownKeepsTheStagedFileThreeStepsAway() {
        var panel = new GitPanel();
        var indexed = new java.util.ArrayList<GitPanel.Selection>();
        panel.onIndex(indexed::add);
        var result = changes();
        panel.adopt(observation(result), Set.of());
        press(panel, KeyStroke.Key.HOME);
        assertNull(panel.selection());

        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, true, result, 2), Set.of());
        press(panel, KeyStroke.Key.SPACE);
        assertTrue(indexed.isEmpty(), "Repository must not turn into a file during refresh");
        press(panel, KeyStroke.Key.ARROW_DOWN); // Branch
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, false, result, 3), Set.of());
        press(panel, KeyStroke.Key.ARROW_DOWN); // Staged
        assertNull(panel.selection());
        press(panel, KeyStroke.Key.ARROW_DOWN);
        press(panel, KeyStroke.Key.SPACE);
        assertEquals(1, indexed.size());
        assertEquals("code.txt", indexed.get(0).request().entry().path().label());
        assertEquals(RepositoryComparison.Kind.STAGED, indexed.get(0).request().kind());
    }

    @Test void homeOnRefreshProgressReturnsToRepositoryWhenProgressDisappears() {
        var panel = new GitPanel();
        var result = changes();
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, true, result, 1), Set.of());
        press(panel, KeyStroke.Key.HOME);
        panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, false, result, 2), Set.of());
        assertNull(panel.selection());
        press(panel, KeyStroke.Key.ARROW_DOWN);
        press(panel, KeyStroke.Key.ARROW_DOWN);
        assertNull(panel.selection());
        press(panel, KeyStroke.Key.ARROW_DOWN);
        assertEquals("Staged · code.txt", panel.selectionStatus());
    }

    private static RepositoryService.Ready changes() {
        var code = new Entry(new GitPath("code.txt".getBytes(StandardCharsets.UTF_8)), null,
            Change.MODIFIED, Change.MODIFIED, false, Submodule.NONE);
        var other = new Entry(new GitPath("other.txt".getBytes(StandardCharsets.UTF_8)), null,
            Change.NONE, Change.UNTRACKED, false, Submodule.NONE);
        return new RepositoryService.Ready(snapshot(List.of(code, other), false));
    }

    private static void press(GitPanel panel, KeyStroke.Key key) {
        var bounds = new Rect(0, 0, 60, 20);
        var focus = new FocusContext(true, true, FocusSpace.root(bounds));
        panel.place(bounds, true, true).handle(KeyStroke.of(key), focus);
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
    @Test void refreshingStatusKeepsGroupHeadersSelectedWhileRowsMove() {
        for (String group : List.of("Unsaved", "Staged", "Unstaged", "Stashes")) {
            var panel = new GitPanel();
            var entry = new Entry(new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)), null,
                Change.MODIFIED, Change.MODIFIED, false, Submodule.NONE);
            var snapshot = snapshot(List.of(entry), false);
            var result = new RepositoryService.Ready(snapshot);
            var dirty = Set.of("file:///repo/dirty.txt");
            panel.adopt(observation(result), dirty);
            panel.adoptStashes(new dev.tuink.project.git.RepositoryStash.Catalog(snapshot,
                List.of(new dev.tuink.project.git.RepositoryStash.Entry("stash@{0}", "b".repeat(40), 1, "saved", "main")), "version", false));
            var bounds = new dev.tuiframe.geometry.Rect(0, 0, 60, 20);
            var focus = new dev.tuiframe.widget.FocusContext(true, true, dev.tuiframe.widget.FocusSpace.root(bounds));
            int header = java.util.stream.IntStream.range(0, panel.rows().size())
                .filter(row -> panel.rows().get(row).contains(group + " (")).findFirst().orElseThrow();
            panel.place(bounds, true, true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.HOME), focus);
            for (int row = 0; row < header; row++)
                panel.place(bounds, true, true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ARROW_DOWN), focus);
            panel.place(bounds, true, true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ENTER), focus);
            assertTrue(panel.rows().contains("▸ " + group + " (1)"), group);
            // A real refresh inserts a status row; the selected header must move with its group.
            panel.adopt(new RepositoryCoordinator.Observation("file:///repo/", 1, true, result, 2), dirty);
            panel.place(bounds, true, true).handle(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ENTER), focus);
            assertTrue(panel.rows().contains("▾ " + group + " (1)"), group);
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
