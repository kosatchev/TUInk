package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryService.*;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryComparison;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitCliRepositoryServiceTest {
    @TempDir Path directory;
    @Test void savedIndexAndWorktreeAreSeparateAndStatusDoesNotRewriteTheIndex() throws Exception {
        Path repo = repository("ordinary");
        Files.writeString(repo.resolve("both.txt"), "base\n"); git(repo, "add", "--", "both.txt"); git(repo, "commit", "-m", "initial");
        Files.writeString(repo.resolve("both.txt"), "staged\n"); git(repo, "add", "--", "both.txt");
        Files.writeString(repo.resolve("both.txt"), "saved after staging\n");
        Files.writeString(repo.resolve("untracked\tline\n名字.txt"), "new");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var modified = Files.getLastModifiedTime(repo.resolve(".git/index"));
        Files.createDirectories(repo.resolve("src/deep"));
        var result = status(repo.resolve("src/deep"));
        assertEquals(repo.resolve("src/deep").toRealPath().toUri().toString(), result.physicalWorkingFolder());
        assertEquals(repo.toRealPath().toUri().toString(), result.location().workTree());
        var both = result.entries().stream().filter(entry -> entry.path().label().equals("both.txt")).findFirst().orElseThrow();
        assertTrue(both.staged()); assertTrue(both.unstaged());
        assertTrue(result.entries().stream().anyMatch(entry -> entry.untracked() && entry.path().utf8().orElseThrow().contains("\tline\n")));
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertEquals(modified, Files.getLastModifiedTime(repo.resolve(".git/index")));
    }
    @Test void lexicalFolderAliasesKeepTheActualWorkingFolderForTreeDecorations() throws Exception {
        Path repo = repository("alias-root"), folder = Files.createDirectories(repo.resolve("src/deep"));
        Files.writeString(folder.resolve("file.txt"), "base"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        Path alias = directory.resolve("folder alias"); Files.createSymbolicLink(alias, folder);
        var result = status(alias);
        assertEquals(repo.toRealPath().toUri().toString(), result.location().workTree());
        assertEquals(folder.toRealPath().toUri().toString(), result.physicalWorkingFolder());
    }
    @Test void unbornDetachedAndLinkedWorktreesHaveExplicitHeadAndIndependentIdentity() throws Exception {
        Path repo = repository("main");
        assertEquals(RepositorySnapshot.HeadKind.UNBORN, status(repo).head().kind());
        Files.writeString(repo.resolve("file"), "initial"); git(repo, "add", "."); git(repo, "commit", "-m", "initial");
        var main = status(repo);
        Path linked = directory.resolve("linked tree"); git(repo, "worktree", "add", "-b", "topic", linked.toString());
        assertTrue(Files.isRegularFile(linked.resolve(".git")));
        var other = status(linked);
        assertEquals("topic", other.head().name());
        assertEquals(main.location().commonDirectory(), other.location().commonDirectory());
        assertNotEquals(main.location().gitDirectory(), other.location().gitDirectory());
        assertNotEquals(main.location().workTree(), other.location().workTree());
        git(linked, "checkout", "--detach");
        assertEquals(RepositorySnapshot.HeadKind.DETACHED, status(linked).head().kind());
    }
    @Test void renameConflictAndSubmoduleStateAreNotFlattenedIntoOrdinaryModifications() throws Exception {
        Path repo = repository("conflicts");
        Files.writeString(repo.resolve("file"), "base\n"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        git(repo, "checkout", "-b", "topic"); Files.writeString(repo.resolve("file"), "topic\n");
        git(repo, "commit", "-am", "topic"); git(repo, "checkout", "main"); Files.writeString(repo.resolve("file"), "main\n");
        git(repo, "commit", "-am", "main");
        assertNotEquals(0, command(repo, "merge", "topic").exitCode());
        assertTrue(status(repo).entries().stream().anyMatch(RepositorySnapshot.Entry::conflict));
        git(repo, "merge", "--abort"); git(repo, "mv", "file", "renamed\tfile");
        var renamed = status(repo).entries().get(0);
        assertEquals(RepositorySnapshot.Change.RENAMED, renamed.index()); assertEquals("file", renamed.originalPath().utf8().orElseThrow());
        git(repo, "commit", "-am", "rename");
        Path sub = repository("sub"); Files.writeString(sub.resolve("nested"), "nested"); git(sub, "add", "."); git(sub, "commit", "-m", "sub");
        git(repo, "-c", "protocol.file.allow=always", "submodule", "add", sub.toString(), "module"); git(repo, "commit", "-am", "module");
        Files.writeString(repo.resolve("module/nested"), "dirty nested"); Files.writeString(repo.resolve("module/new"), "untracked");
        var entry = status(repo).entries().stream().filter(value -> value.path().label().equals("module")).findFirst().orElseThrow();
        assertTrue(entry.submodule().present()); assertTrue(entry.submodule().trackedDirty()); assertTrue(entry.submodule().untrackedDirty());
    }
    @Test void missingGitCancellationAndNonRepositoryHaveDifferentResults() throws Exception {
        var normal = service();
        assertInstanceOf(NotRepository.class, normal.status(directory.toUri().toString(), () -> false));
        assertInstanceOf(Cancelled.class, normal.status(directory.toUri().toString(), () -> true));
        assertTrue(Thread.interrupted());
        var missing = new GitCliRepositoryService(directory.resolve("missing-git").toString(), Map.of(), Duration.ofSeconds(2), 4096, 4096, 10);
        assertEquals(Problem.MISSING_GIT, assertInstanceOf(Failure.class, missing.status(directory.toUri().toString(), () -> false)).problem());
    }
    @Test void inheritedRepositoryOverridesCannotRedirectTheSelectedWorkingFolder() throws Exception {
        Path selected = repository("selected"), other = repository("other");
        Files.writeString(selected.resolve("selected-only"), "selected");
        var environment = new java.util.HashMap<>(System.getenv());
        environment.put("HOME", directory.resolve("git-home").toString());
        environment.put("XDG_CONFIG_HOME", directory.resolve("git-config").toString());
        environment.put("GIT_DIR", other.resolve(".git").toString()); environment.put("GIT_WORK_TREE", other.toString());
        environment.put("GIT_INDEX_FILE", other.resolve("wrong-index").toString());
        var service = new GitCliRepositoryService("git", environment, Duration.ofSeconds(10), 1024 * 1024, 65536, 100);
        var snapshot = assertInstanceOf(Ready.class, service.status(selected.toUri().toString(), () -> false)).snapshot();
        assertEquals(selected.toRealPath().toUri().toString(), snapshot.location().workTree());
        assertEquals("selected-only", snapshot.entries().get(0).path().utf8().orElseThrow());
        assertFalse(Files.exists(other.resolve("wrong-index")));
    }
    @Test @org.junit.jupiter.api.condition.EnabledOnOs({org.junit.jupiter.api.condition.OS.LINUX, org.junit.jupiter.api.condition.OS.MAC})
    void discoveryPreservesDirectoryNewlinesAndIncompleteListsAreExplicit() throws Exception {
        Path repo = repository("repo with\nnewline\n");
        Files.writeString(repo.resolve("first"), "one"); Files.writeString(repo.resolve("second"), "two");
        assertEquals(repo.toRealPath().toUri().toString(), status(repo).location().workTree());
        var service = new GitCliRepositoryService("git", System.getenv(), Duration.ofSeconds(10), 1024 * 1024, 65536, 1);
        var limited = assertInstanceOf(Ready.class, service.status(repo.toUri().toString(), () -> false)).snapshot();
        assertTrue(limited.truncated()); assertEquals(1, limited.entries().size());
    }
    private RepositorySnapshot status(Path folder) {
        return assertInstanceOf(Ready.class, service().status(folder.toUri().toString(), () -> false)).snapshot();
    }
    @Test void comparisonsCaptureSeparateSavedSidesAndMapStagedLinesIntoTheWorkingFile() throws Exception {
        Path repo = repository("diff"); Path file = repo.resolve("file");
        Files.writeString(file, "one\nold\nend\n"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        Files.writeString(file, "one\nstaged\nend\n"); git(repo, "add", ".");
        Files.writeString(file, "prefix\none\nstaged\nend\nextra\n");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var time = Files.getLastModifiedTime(repo.resolve(".git/index"));
        var current = status(repo); var entry = current.entries().getFirst();
        var staged = comparison(current, entry, RepositoryComparison.Kind.STAGED);
        assertTrue(staged.rows().stream().anyMatch(row -> row.marker() == '-' && row.text().equals("old")));
        var mapped = staged.rows().stream().filter(row -> row.marker() == '+' && row.text().equals("staged")).findFirst().orElseThrow();
        assertEquals(2, mapped.sourceLine());
        var unstaged = comparison(current, entry, RepositoryComparison.Kind.UNSTAGED);
        assertTrue(unstaged.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("prefix")));
        assertTrue(service().comparisonCurrent(staged, () -> false));
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertEquals(time, Files.getLastModifiedTime(repo.resolve(".git/index")));
        Files.writeString(file, "prefix\r\none\r\nstaged\r\nend\r\nextra\r\n");
        var crlfState = status(repo); var crlf = comparison(crlfState, crlfState.entries().getFirst(), RepositoryComparison.Kind.STAGED);
        assertEquals(2, crlf.rows().stream().filter(row -> row.marker() == '+' && row.text().equals("staged")).findFirst().orElseThrow().sourceLine());
        assertTrue(service().comparisonCurrent(crlf, () -> false));
        assertFalse(service().comparisonCurrent(staged, () -> false));
        Files.writeString(file, "outside edit\n"); assertFalse(service().comparisonCurrent(staged, () -> false));
    }
    @Test void unbornDeletionAndLiteralRenamesHaveTheirOwnDiffSides() throws Exception {
        Path repo = repository("diff-unborn"); Path file = repo.resolve("old");
        Files.writeString(file, "new without newline"); git(repo, "add", ".");
        var unborn = status(repo); var added = comparison(unborn, unborn.entries().getFirst(), RepositoryComparison.Kind.STAGED);
        assertTrue(added.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("new without newline")));
        assertTrue(added.rows().stream().anyMatch(row -> row.text().contains("No newline")));
        git(repo, "commit", "-m", "base");
        Files.writeString(file, "keep 1\nkeep 2\nkeep 3\nkeep 4\noriginal\n"); git(repo, "commit", "-am", "rename base");
        String renamed = "literal: [x]*\tline\n.txt"; git(repo, "mv", "old", renamed);
        Files.writeString(repo.resolve(renamed), "keep 1\nkeep 2\nkeep 3\nkeep 4\nrenamed edit\n"); git(repo, "add", "--", renamed);
        var rename = status(repo); assertNotNull(rename.entries().getFirst().originalPath());
        var diff = comparison(rename, rename.entries().getFirst(), RepositoryComparison.Kind.STAGED);
        assertTrue(diff.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("renamed edit")));
        git(repo, "commit", "-m", "rename"); git(repo, "rm", "--", renamed);
        var deleted = status(repo); var removed = comparison(deleted, deleted.entries().getFirst(), RepositoryComparison.Kind.STAGED);
        assertNull(removed.source()); assertTrue(removed.rows().stream().anyMatch(row -> row.marker() == '-'));
    }
    @Test void binaryAndOversizedComparisonsAreExplicitAndIndexChangesRevokeNavigation() throws Exception {
        Path repo = repository("diff-limits"); Path file = repo.resolve("file");
        Files.writeString(file, "base\n"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        Files.write(file, new byte[]{1,0,2});
        var state = status(repo); var binary = comparison(state, state.entries().getFirst(), RepositoryComparison.Kind.UNSTAGED);
        assertTrue(binary.notice().contains("Binary")); assertNull(binary.source());
        Files.writeString(file, "small\n"); var smallState = status(repo);
        var small = comparison(smallState, smallState.entries().getFirst(), RepositoryComparison.Kind.UNSTAGED);
        git(repo, "add", "."); assertFalse(service().comparisonCurrent(small, () -> false));
        Files.write(file, new byte[GitComparison.MAX_BYTES + 1]); var largeState = status(repo);
        var result = service().compare(new RepositoryComparison.Request(largeState.location(), largeState.head(), largeState.entries().getFirst(), RepositoryComparison.Kind.UNSTAGED), () -> false);
        assertEquals(Problem.OUTPUT_LIMIT, assertInstanceOf(RepositoryComparison.Failure.class, result).problem());
    }
    @Test void canceledAndStaleHeadComparisonsCannotBePublished() throws Exception {
        Path repo = repository("diff-stale"); Files.writeString(repo.resolve("file"), "base"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        Files.writeString(repo.resolve("file"), "edit"); var state = status(repo);
        var request = new RepositoryComparison.Request(state.location(), state.head(), state.entries().getFirst(), RepositoryComparison.Kind.UNSTAGED);
        assertInstanceOf(RepositoryComparison.Cancelled.class, service().compare(request, () -> true)); assertTrue(Thread.interrupted());
        git(repo, "commit", "-am", "new HEAD");
        assertEquals(Problem.CONTEXT_CHANGED, assertInstanceOf(RepositoryComparison.Failure.class, service().compare(request, () -> false)).problem());
    }
    @Test void switchingBranchesAtTheSameCommitRevokesSavedComparisons() throws Exception {
        Path repo = repository("same-oid-branch");
        Files.writeString(repo.resolve("file"), "base\n"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        Files.writeString(repo.resolve("file"), "working\n");
        var state = status(repo);
        var diff = comparison(state, state.entries().getFirst(), RepositoryComparison.Kind.UNSTAGED);
        assertTrue(service().comparisonCurrent(diff, () -> false));
        git(repo, "branch", "another"); git(repo, "symbolic-ref", "HEAD", "refs/heads/another");
        assertEquals(state.head().objectId(), status(repo).head().objectId());
        assertFalse(service().comparisonCurrent(diff, () -> false));
        var failed = service().compare(diff.request(), () -> false);
        assertEquals(Problem.CONTEXT_CHANGED, assertInstanceOf(RepositoryComparison.Failure.class, failed).problem());
    }

    private RepositoryComparison.Snapshot comparison(RepositorySnapshot state, RepositorySnapshot.Entry entry, RepositoryComparison.Kind kind) {
        return assertInstanceOf(RepositoryComparison.Ready.class,
            service().compare(new RepositoryComparison.Request(state.location(), state.head(), entry, kind), () -> false)).snapshot();
    }
    @Test void objectReadsDoNotInvokeConfiguredDiffTextconvOrCleanFilters() throws Exception {
        Path repo = repository("diff-filters"); Files.writeString(repo.resolve("file"), "base\n");
        git(repo, "add", "."); git(repo, "commit", "-m", "base"); Files.writeString(repo.resolve("file"), "changed\n");
        var state = status(repo); var entry = state.entries().getFirst();
        Path marker = repo.resolve("filter-ran");
        String command = "touch " + marker;
        git(repo, "config", "diff.unsafe.command", command); git(repo, "config", "diff.unsafe.textconv", command);
        git(repo, "config", "filter.unsafe.clean", command);
        Files.writeString(repo.resolve(".gitattributes"), "file diff=unsafe filter=unsafe\n");
        var diff = comparison(state, entry, RepositoryComparison.Kind.UNSTAGED);
        assertTrue(diff.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("changed")));
        assertFalse(Files.exists(marker));
    }
    @Test void staleRenameAndUntrackedSelectionsCannotInventTheCurrentIndexSide() throws Exception {
        Path repo = repository("diff-stale-entry"); Files.writeString(repo.resolve("old"), "base\n");
        git(repo, "add", "."); git(repo, "commit", "-m", "base"); git(repo, "mv", "old", "new");
        var renamed = status(repo); var rename = renamed.entries().getFirst(); assertNotNull(rename.originalPath());
        var request = new RepositoryComparison.Request(renamed.location(), renamed.head(), rename, RepositoryComparison.Kind.STAGED);
        var displayed = assertInstanceOf(RepositoryComparison.Ready.class, service().compare(request, () -> false)).snapshot();
        git(repo, "reset", "--mixed", "HEAD");
        assertFalse(service().comparisonCurrent(displayed, () -> false));
        assertEquals(Problem.CONTEXT_CHANGED, assertInstanceOf(RepositoryComparison.Failure.class, service().compare(request, () -> false)).problem());
        var changed = status(repo); var untracked = changed.entries().stream().filter(RepositorySnapshot.Entry::untracked).findFirst().orElseThrow();
        var untrackedRequest = new RepositoryComparison.Request(changed.location(), changed.head(), untracked, RepositoryComparison.Kind.UNSTAGED);
        git(repo, "add", "--", "new");
        assertEquals(Problem.CONTEXT_CHANGED, assertInstanceOf(RepositoryComparison.Failure.class, service().compare(untrackedRequest, () -> false)).problem());
    }
    @Test void liveBudgetsBoundStatusSavedDiffAndHistoricalBlobsWithoutChangingGit() throws Exception {
        Path repo = repository("budgets"); String payload = ("x".repeat(1023) + "\n").repeat(300);
        Files.writeString(repo.resolve("file"), payload); git(repo, "add", "file"); git(repo, "commit", "-m", "base");
        Files.writeString(repo.resolve("file"), payload + "changed\n");
        for (int i = 0; i < 3; i++) Files.writeString(repo.resolve("untracked-" + i), "new");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var backend = service(); backend.limits(new dev.tuink.project.git.RepositoryLimits(2, 256 * 1024, 5000));
        var small = assertInstanceOf(Ready.class, backend.status(repo.toUri().toString(), () -> false)).snapshot();
        assertEquals(2, small.entries().size()); assertTrue(small.truncated());
        var entry = small.entries().stream().filter(value -> value.path().label().equals("file")).findFirst().orElseThrow();
        var request = new RepositoryComparison.Request(small.location(), small.head(), entry, RepositoryComparison.Kind.UNSTAGED);
        assertEquals(Problem.OUTPUT_LIMIT, assertInstanceOf(RepositoryComparison.Failure.class, backend.compare(request, () -> false)).problem());
        var context = new dev.tuink.project.git.RepositoryBranches.Request(small.location(), small.head());
        var target = new dev.tuink.project.git.RepositoryFileHistory.Target(context, entry.path());
        var page = assertInstanceOf(dev.tuink.project.git.RepositoryFileHistory.PageReady.class,
            backend.fileHistory(dev.tuink.project.git.RepositoryFileHistory.PageRequest.first(target), () -> false)).page();
        var content = new dev.tuink.project.git.RepositoryFileHistory.ContentRequest(
            new dev.tuink.project.git.RepositoryFileHistory.EntryRequest(page, page.entries().getFirst()), false);
        assertEquals(Problem.OUTPUT_LIMIT, assertInstanceOf(dev.tuink.project.git.RepositoryFileHistory.Failure.class,
            backend.fileHistoryContent(content, () -> false)).problem());
        backend.limits(new dev.tuink.project.git.RepositoryLimits(5, 512 * 1024, 5000));
        assertFalse(assertInstanceOf(Ready.class, backend.status(repo.toUri().toString(), () -> false)).snapshot().truncated());
        assertInstanceOf(RepositoryComparison.Ready.class, backend.compare(request, () -> false));
        assertEquals(payload, new String(assertInstanceOf(dev.tuink.project.git.RepositoryFileHistory.ContentReady.class,
            backend.fileHistoryContent(content, () -> false)).content().bytes(), StandardCharsets.UTF_8));
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertEquals(payload + "changed\n", Files.readString(repo.resolve("file")));
    }
    @Test void historyBudgetsApplyToRepositoryAndFilePagesAndDoNotReuseAnOlderCacheLimit() throws Exception {
        Path repo = repository("history-budgets");
        for (int i = 0; i < 4; i++) { Files.writeString(repo.resolve("file"), "version " + i + "\n"); git(repo, "add", "file"); git(repo, "commit", "-m", "v" + i); }
        var backend = service(); var status = assertInstanceOf(Ready.class, backend.status(repo.toUri().toString(), () -> false)).snapshot();
        var context = new dev.tuink.project.git.RepositoryBranches.Request(status.location(), status.head());
        var file = new dev.tuink.project.git.RepositoryFileHistory.Target(context, new dev.tuink.project.git.GitPath("file".getBytes(StandardCharsets.UTF_8)),
            dev.tuink.project.git.RepositoryFileHistory.View.ALL_LOCAL);
        var target = new dev.tuink.project.git.RepositoryHistory.Target(context, null);
        backend.limits(new dev.tuink.project.git.RepositoryLimits(5000, 1024 * 1024, 2));
        var history = assertInstanceOf(dev.tuink.project.git.RepositoryHistory.PageReady.class,
            backend.history(dev.tuink.project.git.RepositoryHistory.PageRequest.first(target), () -> false)).page();
        assertEquals(2, history.commits().size()); assertTrue(history.hasMore());
        var limited = assertInstanceOf(dev.tuink.project.git.RepositoryFileHistory.PageReady.class,
            backend.fileHistory(dev.tuink.project.git.RepositoryFileHistory.PageRequest.first(file), () -> false)).page();
        assertEquals(2, limited.entries().size()); assertTrue(limited.hasMore());
        backend.limits(dev.tuink.project.git.RepositoryLimits.defaults());
        var complete = assertInstanceOf(dev.tuink.project.git.RepositoryFileHistory.PageReady.class,
            backend.fileHistory(dev.tuink.project.git.RepositoryFileHistory.PageRequest.first(file), () -> false)).page();
        assertEquals(4, complete.entries().size()); assertFalse(complete.hasMore());
    }
    @Test void capabilitiesAreLocalAndMissingGitIsAVisibleTypedFailure() throws Exception {
        Path repo = repository("capabilities");
        var result = assertInstanceOf(dev.tuink.project.git.RepositoryCapabilities.Ready.class, service().capabilities(repo.toUri().toString(), () -> false));
        assertTrue(result.snapshot().version().startsWith("git version ")); assertTrue(result.snapshot().supported());
        assertTrue(result.snapshot().operations().stream().anyMatch(value -> value.startsWith("Stage/Unstage")));
        assertTrue(result.snapshot().operations().stream().anyMatch(value -> value.startsWith("Local branches")));
        var missing = new GitCliRepositoryService(directory.resolve("missing-git").toString(), Map.of(), Duration.ofSeconds(1), 4096, 4096, 20);
        assertEquals(Problem.MISSING_GIT, assertInstanceOf(dev.tuink.project.git.RepositoryCapabilities.Failure.class,
            missing.capabilities(repo.toUri().toString(), () -> false)).problem());
    }
    private GitCliRepositoryService service() {
        var environment = new java.util.HashMap<>(System.getenv());
        environment.put("HOME", directory.resolve("git-home").toString());
        environment.put("XDG_CONFIG_HOME", directory.resolve("git-config").toString());
        return new GitCliRepositoryService("git", environment, Duration.ofSeconds(10), 4 * 1024 * 1024, 65536, 5000);
    }
    private Path repository(String name) throws Exception {
        Path path = Files.createDirectories(directory.resolve(name)); git(path, "init", "-b", "main"); return path;
    }
    private record Command(int exitCode, String text) {}
    private Command command(Path repo, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true);
        process.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        process.environment().put("GIT_CONFIG_NOSYSTEM", "1"); process.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-global-config").toString());
        var running = process.start(); running.getOutputStream().close();
        String output = new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(running.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); return new Command(running.exitValue(), output);
    }
    private void git(Path repo, String... args) throws Exception {
        var result = command(repo, args); assertEquals(0, result.exitCode(), result.text());
    }
}
