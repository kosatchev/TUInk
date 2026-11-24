package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitWorktreeRetirementTest {
    @TempDir Path root;
    private GitWorktreesTest fixture() throws Exception {
        var t = new GitWorktreesTest(); t.root = root; t.fixture(); return t;
    }
    private record Child(Path worktree, Path administration, String commit) {}
    private Child child(GitWorktreesTest t) throws Exception {
        Path worktree = root.resolve("side"); t.create(worktree, "side");
        t.f.git(worktree, "-c", "protocol.file.allow=always", "submodule", "add", t.f.bare.toString(), "child space");
        Path child = worktree.resolve("child space");
        Files.writeString(child.resolve("unique.txt"), "unpublished child data\n");
        t.f.git(child, "add", "unique.txt"); t.f.git(child, "commit", "-m", "UNPUBLISHED CHILD HISTORY");
        String commit = t.f.git(child, "rev-parse", "HEAD").strip();
        Path administration = Path.of(t.f.git(child, "rev-parse", "--absolute-git-dir").strip());
        t.f.git(worktree, "add", "."); t.f.git(worktree, "commit", "-m", "PIN CHILD");
        return new Child(worktree, administration, commit);
    }
    private Path artifact(GitWorktreesTest t, String name) throws Exception {
        try (var walk = Files.walk(t.f.work.resolve(".git/tuink/operations"))) {
            return walk.filter(path -> path.getFileName().toString().equals(name)).findFirst().orElseThrow();
        }
    }
    private void assertHistory(GitWorktreesTest t, Path administration, String commit) throws Exception {
        assertEquals("unpublished child data\n", t.f.git(root, "--git-dir=" + administration,
            "--work-tree=" + root, "show", commit + ":unique.txt"));
        assertEquals(commit, t.f.git(root, "--git-dir=" + administration,
            "--work-tree=" + root, "rev-parse", "HEAD").strip());
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void removalPreservesChildHistoryIncludingADeinitializedSubmodule(boolean deinitialize) throws Exception {
        var t = fixture(); var child = child(t);
        if (deinitialize) t.f.git(child.worktree(), "submodule", "deinit", "--", "child space");
        Path admin = Path.of(t.f.git(child.worktree(), "rev-parse", "--absolute-git-dir").strip());
        Files.writeString(admin.resolve("unknown-owned-resource"), "unmodeled metadata\n");
        String branch = t.git("rev-parse", "side");
        var result = t.write(t.plan(t.spec(RepositoryWorktrees.Action.REMOVE, t.entry(child.worktree()), null, "", "")));
        assertTrue(result.succeeded(), result.message());
        assertFalse(Files.exists(child.worktree())); assertFalse(Files.exists(admin));
        Path preserved = artifact(t, "preserved-administration");
        assertEquals("unmodeled metadata\n", Files.readString(preserved.resolve("unknown-owned-resource")));
        assertHistory(t, preserved.resolve("modules/child space"), child.commit());
        assertEquals(branch, t.git("rev-parse", "side"));
        assertTrue(result.message().contains("Recovery:"));
    }
    @Test void pruningMissingRecordsRetainsTheirChildObjectStores() throws Exception {
        var t = fixture(); var child = child(t);
        Files.move(child.worktree(), root.resolve("relocated externally"));
        var result = t.write(t.plan(t.spec(RepositoryWorktrees.Action.PRUNE, null, null, "", "")));
        assertTrue(result.succeeded(), result.message());
        assertTrue(t.catalog().entries().stream().noneMatch(entry -> entry.directory().equals(child.worktree().toUri().toString())));
        assertHistory(t, artifact(t, "preserved-administration-0").resolve("modules/child space"), child.commit());
    }
    @Test void aRetargetedGitLinkCannotRetireTheMainRepositoryAdministration() throws Exception {
        var t = fixture(); Path side = root.resolve("side"); t.create(side, "side");
        Files.writeString(side.resolve(".git"), "gitdir: " + t.f.work.resolve(".git") + "\n");
        assertInstanceOf(RepositoryWorktrees.Failure.class, t.f.service.prepareWorktree(
            t.spec(RepositoryWorktrees.Action.REMOVE, t.entry(side), null, "", ""), () -> false));
        assertEquals("base\n", t.git("show", "main:file.txt"));
        assertTrue(Files.isDirectory(t.f.work.resolve(".git/objects")));
    }
    @Test void writesThroughAnOpenChildAdministrationDescriptorSurviveRetirement() throws Exception {
        var t = fixture(); var child = child(t);
        try (var stream = Files.newDirectoryStream(child.administration())) {
            Assumptions.assumeTrue(stream instanceof SecureDirectoryStream<?>);
            @SuppressWarnings("unchecked") var opened = (SecureDirectoryStream<Path>) stream;
            var once = new AtomicBoolean();
            var monitor = new RepositoryOperation.Monitor() {
                @Override public void phase(RepositoryOperation.Phase phase) {
                    if (phase == RepositoryOperation.Phase.PUBLISHING && once.compareAndSet(false, true))
                        try (var file = opened.newByteChannel(Path.of("late-metadata"), Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))) {
                            file.write(ByteBuffer.wrap("late child bytes\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                        } catch (Exception failure) { throw new AssertionError(failure); }
                }
            };
            var result = t.f.service.write(t.plan(t.spec(RepositoryWorktrees.Action.REMOVE, t.entry(child.worktree()), null, "", "")), monitor, () -> false);
            assertTrue(result.succeeded(), result.message()); assertTrue(once.get());
            Path preserved = artifact(t, "preserved-administration").resolve("modules/child space");
            assertEquals("late child bytes\n", Files.readString(preserved.resolve("late-metadata")));
            assertHistory(t, preserved, child.commit());
        }
    }
    @Test void nativeCleanupCannotBypassStoreRetirement() throws Exception {
        var t = fixture(); var process = new GitProcess("git", t.f.env, 65536, 65536);
        for (var args : List.of(List.of("worktree", "remove", "--force", "missing"), List.of("worktree", "prune")))
            assertThrows(java.io.IOException.class, () -> process.ownedWrite(t.f.work, args, new byte[0], null,
                System.nanoTime() + 10_000_000_000L, () -> false, RepositoryOperation.Monitor.NONE));
    }
    @Test void anInterruptedRetirementKeepsBothPhysicalStoresAndCannotConfirmSuccess() throws Exception {
        var t=fixture();var child=child(t);
        var plan=t.plan(t.spec(RepositoryWorktrees.Action.REMOVE,t.entry(child.worktree()),null,"",""));
        var monitor=new RepositoryOperation.Monitor(){
            @Override public void phase(RepositoryOperation.Phase phase) {
                if(phase==RepositoryOperation.Phase.PUBLISHING)throw new IllegalStateException("Injected retirement stop");
            }
        };
        var result=t.f.service.write(plan,monitor,()->false);
        assertFalse(result.succeeded());assertFalse(t.f.service.checkWrite(plan,result.token()).succeeded());
        assertEquals("unpublished child data\n",Files.readString(artifact(t,"preserved-worktree").resolve("child space/unique.txt")));
        assertHistory(t,child.administration(),child.commit());
        try(var walk=Files.walk(t.f.work.resolve(".git/tuink/operations"))) {
            assertTrue(walk.filter(path->path.getFileName().toString().equals("manifest.json"))
                .anyMatch(path->{try{return Files.readString(path).contains("INTERRUPTED");}catch(Exception failure){return false;}}));
        }
    }
}
