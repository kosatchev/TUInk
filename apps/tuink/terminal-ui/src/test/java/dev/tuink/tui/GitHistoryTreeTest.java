package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryBranches.*;
import dev.tuink.project.git.RepositoryHistory.*;
import dev.tuink.project.git.RepositorySnapshot;
import java.util.*;
import org.junit.jupiter.api.Test;

class GitHistoryTreeTest {
    private static final String VERSION = "f".repeat(64);
    private static String oid(int value) { return "%040x".formatted(value); }
    private static Catalog catalog() {
        var context = new Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", oid(5), "", 0, 0));
        var refs = new ArrayList<Ref>();
        for (int i = 1; i <= 5; i++) {
            String name = i == 5 ? "main" : "topic" + i;
            refs.add(new Ref("refs/heads/" + name, name, oid(i), RepositoryBranches.Scope.LOCAL, "local " + name, "", "", Tracking.NONE, 0, 0));
        }
        refs.add(new Ref("refs/remotes/origin/main", "origin/main", oid(8), RepositoryBranches.Scope.REMOTE, "remote", "", "", Tracking.NONE, 0, 0));
        return new Catalog(context, refs, List.of(new Tag("refs/tags/v1", "v1", oid(9), oid(5))), false, 0);
    }
    private static GitHistoryTree tree() { var tree = new GitHistoryTree(); tree.accept(catalog()); return tree; }
    private static GitHistoryTree.Source source(GitHistoryTree.Group group, String name) { return new GitHistoryTree.Source(group, name); }
    private static Page page(PageRequest request, int count, boolean more) {
        var commits = new ArrayList<Commit>();
        for (int i = 0; i < count; i++) commits.add(new Commit(oid(request.offset() + i + 1), List.of(), "Author", "Date", "commit " + (request.offset() + i)));
        return new Page(request, commits, more, false, VERSION);
    }
    @Test void eachBranchCategoryOwnsItsAllSourceAndTagsHaveNoAllOrBranchLevel() {
        var tree = tree(); tree.toggle(GitHistoryTree.Group.REMOTE); tree.toggle(GitHistoryTree.Group.TAGS);
        var local = source(GitHistoryTree.Group.LOCAL, "");
        var remote = source(GitHistoryTree.Group.REMOTE, "");
        assertEquals(1, tree.rows().stream().filter(row -> local.equals(row.source()) && row.kind() == GitHistoryTree.Kind.SOURCE).count());
        assertEquals(1, tree.rows().stream().filter(row -> remote.equals(row.source()) && row.kind() == GitHistoryTree.Kind.SOURCE).count());
        assertTrue(tree.rows().stream().noneMatch(row -> row.source() != null && row.source().group() == GitHistoryTree.Group.TAGS && row.source().all()));
        tree.open(local); var locals = tree.takeRequest(); assertEquals(dev.tuink.project.git.RepositoryHistory.Scope.LOCAL_BRANCHES, locals.target().scope());
        assertFalse(locals.target().roots().contains(oid(8)));
        tree.open(remote); var remotes = tree.takeRequest(); assertEquals(List.of(oid(8)), remotes.target().roots());
        assertEquals(remote, tree.active());
    }
    @Test void switchingSourcesCollapsesTheOldGraphAndRestoresItsCommitAndViewport() {
        var tree = tree(); var local = source(GitHistoryTree.Group.LOCAL, "refs/heads/main");
        tree.open(local); tree.accept(page(tree.takeRequest(), 6, false));
        int at = java.util.stream.IntStream.range(0, tree.rows().size()).filter(i -> tree.rows().get(i).kind() == GitHistoryTree.Kind.COMMIT
            && tree.rows().get(i).commit().commit().objectId().equals(oid(4))).findFirst().orElseThrow();
        tree.position(at, at - 2);
        var remote = source(GitHistoryTree.Group.REMOTE, "");
        tree.toggle(GitHistoryTree.Group.REMOTE);
        int other = java.util.stream.IntStream.range(0, tree.rows().size()).filter(i -> remote.equals(tree.rows().get(i).source())).findFirst().orElseThrow();
        tree.position(other, Math.max(0, other - 2));
        tree.open(remote); tree.accept(page(tree.takeRequest(), 2, false));
        assertTrue(tree.rows().stream().filter(row -> row.kind() == GitHistoryTree.Kind.COMMIT).allMatch(row -> remote.equals(row.source())));
        tree.open(local); assertFalse(tree.requestReady());
        assertEquals(oid(4), tree.selectedRow().commit().commit().objectId());
        assertEquals(tree.selectedIndex() - 2, tree.firstVisible());
    }
    @Test void aLatePageFromAnotherSourceCannotReplaceTheNewGraphOrCancelItsRead() {
        var tree = tree(); tree.open(source(GitHistoryTree.Group.LOCAL, "")); var old = tree.takeRequest();
        tree.open(source(GitHistoryTree.Group.REMOTE, "")); var next = tree.takeRequest();
        tree.accept(page(old, 2, false)); assertEquals(0, tree.loaded()); assertTrue(tree.reading());
        tree.accept(page(next, 1, false)); assertEquals(1, tree.loaded()); assertFalse(tree.reading());
    }
    @Test void changingOrderReloadsTheActiveSourceAndAppliesToLaterExpansions() {
        var tree = tree(); tree.open(source(GitHistoryTree.Group.LOCAL, "")); tree.accept(page(tree.takeRequest(), 2, false));
        tree.toggleOrder(); var chronological = tree.takeRequest(); assertEquals(Order.CHRONOLOGICAL, chronological.target().order());
        tree.accept(page(chronological, 2, false));
        tree.open(source(GitHistoryTree.Group.REMOTE, "")); assertEquals(Order.CHRONOLOGICAL, tree.takeRequest().target().order());
    }
    @Test void aRefCreatedWhileTheFilterIsActiveBecomesSelectedWhenItsCatalogArrives() {
        var tree = tree(); var before = catalog(); tree.filter("new-tag");
        assertFalse(tree.expanded(GitHistoryTree.Group.TAGS));
        var tags = new ArrayList<>(before.tags()); tags.add(new Tag("refs/tags/new-tag", "new-tag", oid(5), oid(5)));
        tree.accept(new Catalog(before.request(), before.refs(), tags, false, 0));
        assertTrue(tree.expanded(GitHistoryTree.Group.TAGS));
        assertEquals(source(GitHistoryTree.Group.TAGS, "refs/tags/new-tag"), tree.selectedRow().source());

        tree.filter("main");
        var selected = source(GitHistoryTree.Group.REMOTE, "refs/remotes/origin/main");
        int index = java.util.stream.IntStream.range(0, tree.rows().size()).filter(i -> selected.equals(tree.rows().get(i).source())).findFirst().orElseThrow();
        tree.position(index, 1); tags.add(new Tag("refs/tags/another", "another", oid(5), oid(5)));
        tree.accept(new Catalog(before.request(), before.refs(), tags, false, 0));
        assertEquals(selected, tree.selectedRow().source()); assertEquals(1, tree.firstVisible());
    }
    @Test void aCatalogRefreshKeepsTheSelectedCommitAndViewportWhileItsBranchFilterIsActive() {
        var tree = tree(); var before = catalog(); tree.filter("main");
        tree.open(source(GitHistoryTree.Group.LOCAL, "refs/heads/main")); tree.accept(page(tree.takeRequest(), 6, false));
        int at = java.util.stream.IntStream.range(0, tree.rows().size()).filter(i -> tree.rows().get(i).kind() == GitHistoryTree.Kind.COMMIT
            && tree.rows().get(i).commit().commit().objectId().equals(oid(4))).findFirst().orElseThrow();
        tree.position(at, at - 2);
        var tags = new ArrayList<>(before.tags()); tags.add(new Tag("refs/tags/new-tag", "new-tag", oid(5), oid(5)));
        tree.accept(new Catalog(before.request(), before.refs(), tags, false, 0)); tree.accept(page(tree.takeRequest(), 6, false));
        assertEquals(oid(4), tree.selectedRow().commit().commit().objectId()); assertEquals(at - 2, tree.firstVisible());
    }
    @Test void tagsDecorateTheirCommitWithoutChangingItsMetadataColumn() {
        var tree = tree(); tree.open(source(GitHistoryTree.Group.TAGS, "refs/tags/v1")); var request = tree.takeRequest();
        var commit = new Commit(oid(5), List.of(), "Author", "Date", "Tagged commit");
        tree.accept(new Page(request, List.of(commit), false, false, VERSION));
        var row = tree.rows().stream().filter(value -> value.kind() == GitHistoryTree.Kind.COMMIT).findFirst().orElseThrow();
        assertEquals("[v1]", row.suffix()); assertEquals(6, row.ink().text().length());
        assertEquals(6, tree.rows().stream().filter(value -> value.kind() == GitHistoryTree.Kind.METADATA).findFirst().orElseThrow().ink().text().length());
        assertTrue(GitBranchesPanel.rowText(row, 30).endsWith("[v1]"));
    }
    @Test void evictedHistoryReloadsAndRestoresItsRememberedSelection() {
        var tree = tree(); var first = source(GitHistoryTree.Group.LOCAL, "refs/heads/topic1");
        tree.open(first); tree.accept(page(tree.takeRequest(), 2, false));
        int selected = java.util.stream.IntStream.range(0, tree.rows().size()).filter(i -> tree.rows().get(i).kind() == GitHistoryTree.Kind.COMMIT).findFirst().orElseThrow();
        tree.position(selected, 1);
        for (String ref : List.of("topic2", "topic3", "topic4", "main")) {
            tree.open(source(GitHistoryTree.Group.LOCAL, "refs/heads/" + ref)); tree.accept(page(tree.takeRequest(), 2, false));
        }
        tree.open(source(GitHistoryTree.Group.REMOTE, "")); tree.accept(page(tree.takeRequest(), 1, false));
        tree.open(first); assertTrue(tree.requestReady()); tree.accept(page(tree.takeRequest(), 2, false));
        assertEquals(oid(1), tree.selectedRow().commit().commit().objectId());
    }
}
