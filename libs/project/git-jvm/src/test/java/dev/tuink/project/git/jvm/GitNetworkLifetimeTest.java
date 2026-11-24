package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitNetworkLifetimeTest {
    @TempDir Path root;
    GitNetworkTest fixture;

    @BeforeEach void setup() throws Exception {
        fixture = new GitNetworkTest();
        fixture.root = root;
        fixture.fixture();
    }

    GitCliRepositoryService service(String body) throws Exception {
        Path wrapper = root.resolve("git-transport");
        Files.writeString(wrapper, "#!/bin/sh\n" + body + "\nexec /usr/bin/git \"$@\"\n");
        assertTrue(wrapper.toFile().setExecutable(true));
        return new GitCliRepositoryService(wrapper.toString(), fixture.env,
                Duration.ofSeconds(15), 8 * 1024 * 1024, 65536, 5000);
    }

    void await(Path marker) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(marker) && System.nanoTime() < deadline) Thread.sleep(25);
        assertTrue(Files.exists(marker), "Transport did not start");
    }

    @Test void cancellingFetchStopsTheTransportAndPreservesHeadIndexAndWorkingFiles() throws Exception {
        Path marker = root.resolve("fetch-started");
        var service = service("for arg do if test \"$arg\" = fetch; then touch '" + marker + "'; sleep 30; fi; done");
        var plan = fixture.plan(Action.FETCH);
        String head = fixture.head(fixture.work);
        byte[] index = Files.readAllBytes(fixture.work.resolve(".git/index"));
        Files.writeString(fixture.work.resolve("file.txt"), "keep working text\n");
        var stopped = new AtomicBoolean();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> service.networkWrite(plan, Authentication.NONE,
                    RepositoryOperation.Monitor.NONE, stopped::get));
            await(marker); stopped.set(true);
            assertTrue(result.get(8, TimeUnit.SECONDS).stopped());
        }
        assertEquals(head, fixture.head(fixture.work));
        assertArrayEquals(index, Files.readAllBytes(fixture.work.resolve(".git/index")));
        assertEquals("keep working text\n", Files.readString(fixture.work.resolve("file.txt")));
    }

    @Test void cloneCancellationKeepsItsPartialDirectoryAndReportsTheObservedState() throws Exception {
        Path target = root.resolve("partial-clone"), marker = root.resolve("clone-started");
        var service = service("clone=no; destination=''; for arg do destination=$arg; if test \"$arg\" = clone; then clone=yes; fi; done; "
                + "if test \"$clone\" = yes; then mkdir -p \"$destination\"; printf partial > \"$destination/partial\"; touch '" + marker + "'; sleep 30; fi");
        var request = new Creation(CreationKind.CLONE, target.toUri().toString(), fixture.bare.toString(), "", false);
        var stopped = new AtomicBoolean();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> service.networkWrite(request, Authentication.NONE,
                    RepositoryOperation.Monitor.NONE, stopped::get));
            await(marker); stopped.set(true);
            var receipt = result.get(8, TimeUnit.SECONDS);
            assertFalse(receipt.succeeded());
            assertNotEquals(RepositoryStage.Outcome.UNKNOWN, receipt.outcome());
            assertTrue(receipt.stopped());
            assertFalse(Files.exists(target), "A cancelled owned clone must not publish its destination");
            try(var directories=Files.list(root)) {
                Path owned=directories.filter(path->path.getFileName().toString().startsWith(".tuink-create-")).findFirst().orElseThrow();
                assertEquals("partial",Files.readString(owned.resolve("repository/partial")));
                assertTrue(receipt.message().contains(owned.toUri().toString()),receipt.message());
            }
        }
    }

    @Test void failedClonePreservesExistingFilesAndRejectsAnUnwritableDestination() throws Exception {
        Path missing = root.resolve("missing-clone");
        var result = fixture.write(new Creation(CreationKind.CLONE, missing.toUri().toString(),
                root.resolve("missing-server.git").toString(), "", false));
        assertFalse(result.succeeded());
        assertNotEquals(RepositoryStage.Outcome.UNKNOWN, result.outcome());
        assertFalse(Files.exists(missing));
        assertTrue(result.message().contains("Recovery:"),result.message());
        Path denied = Files.createDirectory(root.resolve("denied"));
        Files.setPosixFilePermissions(denied, PosixFilePermissions.fromString("r-x------"));
        try {
            var refused = fixture.write(new Creation(CreationKind.CLONE,
                    denied.resolve("target").toUri().toString(), fixture.bare.toString(), "", false));
            assertFalse(refused.succeeded());
            assertFalse(Files.exists(denied.resolve("target")));
        } finally {
            Files.setPosixFilePermissions(denied, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test void anOrdinaryPushRejectedByTheServerHasAKnownUnchangedResult() throws Exception {
        var plan = fixture.plan(fixture.selection(Action.PUSH, "main", "rejected", false, List.of()));
        Path hook = fixture.bare.resolve("hooks/pre-receive");
        Files.writeString(hook, "#!/bin/sh\nprintf '%s\\n' 'Fixture server refuses this update' >&2\nexit 1\n");
        assertTrue(hook.toFile().setExecutable(true));
        var result = fixture.write(plan);
        assertFalse(result.succeeded());
        assertEquals(RepositoryStage.Outcome.UNCHANGED, result.outcome(), result.message());
        assertEquals("", fixture.git(fixture.bare, "for-each-ref", "--format=%(refname)", "refs/heads/rejected"));
    }

    @Test void serverDeletionRefusesBothATagAndABranchThatMovedAfterReview() throws Exception {
        fixture.git(fixture.work, "tag", "moving");
        fixture.git(fixture.work, "push", "origin", "refs/tags/moving");
        var tag = fixture.plan(fixture.selection(Action.DELETE_TAG, "", "moving", false, List.of()));
        fixture.serverCommit("server.txt", "server\n");
        String changed = fixture.head(fixture.other);
        fixture.git(fixture.bare, "update-ref", "refs/tags/moving", changed);
        assertFalse(fixture.write(tag).succeeded());
        assertEquals(changed, fixture.git(fixture.bare, "rev-parse", "refs/tags/moving").strip());
        fixture.git(fixture.bare, "update-ref", "refs/heads/moving", fixture.head(fixture.work));
        var branch = fixture.plan(fixture.selection(Action.DELETE_BRANCH, "", "moving", false, List.of()));
        fixture.git(fixture.bare, "update-ref", "refs/heads/moving", changed);
        assertFalse(fixture.write(branch).succeeded());
        assertEquals(changed, fixture.git(fixture.bare, "rev-parse", "refs/heads/moving").strip());
    }

    @Test void anUnconfirmedPushRequiresAnExplicitServerCheckBeforeAnotherWrite() throws Exception {
        var plan = fixture.plan(fixture.selection(Action.PUSH, "main", "unknown", false, List.of()));
        Path marker = root.resolve("connection-lost");
        var service = service("for arg do\nif test \"$arg\" = push; then touch '" + marker + "'; exit 128; fi\n"
                + "if test \"$arg\" = ls-remote && test -f '" + marker + "'; then exit 128; fi\ndone");
        var result = service.networkWrite(plan, Authentication.NONE, RepositoryOperation.Monitor.NONE, () -> false);
        assertEquals(RepositoryStage.Outcome.UNKNOWN, result.outcome());
        assertFalse(result.succeeded());
        Files.delete(marker);
        var checked = service.checkNetwork(plan, result.token(), Authentication.NONE);
        assertEquals(RepositoryStage.Outcome.UNCHANGED, checked.outcome(), checked.message());
        assertTrue(checked.message().contains("observed now"), checked.message());
        assertEquals("", fixture.git(fixture.bare, "for-each-ref", "--format=%(refname)", "refs/heads/unknown"));
    }
}
