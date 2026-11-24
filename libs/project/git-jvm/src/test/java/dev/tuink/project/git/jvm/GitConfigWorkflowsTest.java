package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class GitConfigWorkflowsTest {
    enum Flow { REMOTE, PUSH_UPSTREAM, BRANCH_UPSTREAM, IDENTITY, SIGNING }
    @TempDir Path root;
    private GitNetworkTest fixture;
    private Path alias, target;

    @BeforeEach void setup() throws Exception {
        fixture = new GitNetworkTest(); fixture.root = root; fixture.fixture();
        Path shared = Files.createDirectory(root.resolve("shared"));
        target = shared.resolve("repository.conf"); alias = fixture.work.resolve(".git/config");
        Files.move(alias, target);
        Files.createSymbolicLink(alias, alias.getParent().relativize(target));
    }

    private RepositoryWrite.Request request(Flow flow) throws Exception {
        var service = fixture.service;
        return switch (flow) {
            case REMOTE -> new RepositoryNetwork.Change(fixture.catalog(), RepositoryNetwork.ConfigAction.EDIT,
                "origin", fixture.bare.toString(), fixture.other.toString());
            case PUSH_UPSTREAM -> fixture.plan(fixture.selection(RepositoryNetwork.Action.PUSH, "main", "published", true, List.of()));
            case IDENTITY -> new RepositoryIdentity.Change(assertInstanceOf(RepositoryIdentity.Ready.class,
                service.identity(fixture.work.toUri().toString(), RepositoryIdentity.Scope.REPOSITORY, () -> false)).snapshot(),
                "Changed Author", "changed@example.invalid");
            case SIGNING -> {
                var settings = assertInstanceOf(RepositorySigning.Ready.class, service.signing(fixture.context(), () -> false)).settings();
                yield assertInstanceOf(RepositorySigning.Prepared.class, service.prepareSigning(new RepositorySigning.Spec(settings,
                    "ssh", "public-key", RepositorySigning.Policy.SIGN, RepositorySigning.Policy.UNSIGNED), () -> false)).plan();
            }
            case BRANCH_UPSTREAM -> {
                var context = fixture.context();
                var selected = new RepositoryRefs.Target(context.location(), context.head(), "refs/heads/main",
                    context.head().objectId(), context.head().objectId());
                var preview = assertInstanceOf(RepositoryRefs.Ready.class, service.refPreview(selected, () -> false)).preview();
                yield new RepositoryRefs.Change(preview, RepositoryRefs.Action.CLEAR_UPSTREAM, "", null, false, "", false, false);
            }
        };
    }

    private RepositoryWrite.Result write(RepositoryWrite.Request request) {
        return request instanceof RepositoryNetwork.Change || request instanceof RepositoryNetwork.Plan
            ? fixture.write(request) : fixture.service.write(request, RepositoryOperation.Monitor.NONE, () -> false);
    }

    @ParameterizedTest @EnumSource(Flow.class)
    void everyConfigWorkflowPreservesTheAliasAndUpdatesItsPhysicalTarget(Flow flow) throws Exception {
        String head = fixture.head(fixture.work); byte[] index = Files.readAllBytes(fixture.work.resolve(".git/index"));
        String original = Files.readString(target);
        var result = write(request(flow)); assertTrue(result.succeeded(), result.message());
        assertTrue(Files.isSymbolicLink(alias)); assertEquals(target, alias.toRealPath());
        assertNotEquals(original, Files.readString(target));
        assertEquals(Files.readString(target), Files.readString(alias));
        assertEquals(head, fixture.head(fixture.work)); assertArrayEquals(index, Files.readAllBytes(fixture.work.resolve(".git/index")));
        assertFalse(Files.exists(target.resolveSibling("repository.conf.lock")));
        assertFalse(Files.exists(alias.resolveSibling("config.lock")));
        switch (flow) {
            case REMOTE -> assertEquals(fixture.other + "\n", fixture.git(fixture.work, "config", "remote.origin.pushurl"));
            case PUSH_UPSTREAM -> assertEquals("refs/heads/published\n", fixture.git(fixture.work, "config", "branch.main.merge"));
            case BRANCH_UPSTREAM -> assertEquals("", fixture.catalog().upstreamRemote());
            case IDENTITY -> assertEquals("Changed Author\n", fixture.git(fixture.work, "config", "--local", "user.name"));
            case SIGNING -> assertEquals("ssh\n", fixture.git(fixture.work, "config", "gpg.format"));
        }
    }

    @ParameterizedTest @EnumSource(value = Flow.class, names = "PUSH_UPSTREAM", mode = EnumSource.Mode.EXCLUDE)
    void allLocalConfigWorkflowsRespectThePhysicalTargetsForeignLock(Flow flow) throws Exception {
        var request = request(flow); String original = Files.readString(target);
        Path lock = Files.writeString(target.resolveSibling("repository.conf.lock"), "foreign lock");
        var result = write(request); assertFalse(result.succeeded(), result.message());
        assertEquals("foreign lock", Files.readString(lock)); assertEquals(original, Files.readString(target));
        assertTrue(Files.isSymbolicLink(alias)); assertEquals(target, alias.toRealPath());
    }

    @Test void globalIdentityKeepsItsRelativeAliasAndLeavesRepositoryConfigurationUntouched() throws Exception {
        Path global = fixture.home.resolve(".gitconfig"), shared = root.resolve("shared/global.conf");
        Files.writeString(shared, "[user]\n\tname = Original\n\temail = original@example.invalid\n");
        Files.createSymbolicLink(global, global.getParent().relativize(shared));
        byte[] repositoryConfig = Files.readAllBytes(target);
        var before = assertInstanceOf(RepositoryIdentity.Ready.class, fixture.service.identity(fixture.work.toUri().toString(),
            RepositoryIdentity.Scope.GLOBAL, () -> false)).snapshot();
        var result = fixture.service.write(new RepositoryIdentity.Change(before, "Global Author", "global@example.invalid"),
            RepositoryOperation.Monitor.NONE, () -> false);
        assertTrue(result.succeeded(), result.message());
        assertTrue(Files.isSymbolicLink(global)); assertEquals(shared, global.toRealPath());
        assertTrue(Files.readString(shared).contains("Global Author"));
        assertArrayEquals(repositoryConfig, Files.readAllBytes(target)); assertTrue(Files.isSymbolicLink(alias));
    }

    @ParameterizedTest @ValueSource(strings = {"absolute", "relative", "new", "symbolic", "parent", "parent-relative", "parent-new"})
    void globalIdentityUsesTheNativeEnvironmentOverrideWithoutChangingHomeOrRepositoryConfig(String kind) throws Exception {
        Path homeConfig = fixture.home.resolve(".gitconfig"), xdgConfig = fixture.home.resolve(".config/git/config");
        String ignored = "[user]\n name = Ignored\n email = ignored@example.invalid\n";
        Files.writeString(homeConfig, ignored); Files.createDirectories(xdgConfig.getParent()); Files.writeString(xdgConfig, ignored);
        Path configured = root.resolve("shared/custom-global.conf"), physical = configured;
        boolean newConfig = kind.equals("new") || kind.equals("parent-new");
        if (!newConfig) Files.writeString(physical,
            "[user]\n name = Original\n email = original@example.invalid\n[unrelated]\n value = retained\n");
        if (kind.equals("symbolic")) {
            configured = fixture.work.resolve("global-alias");
            Files.createSymbolicLink(configured, configured.getParent().relativize(physical));
        }
        Path directoryAlias = fixture.work.resolve("directory-alias"), unrelated = fixture.work.resolve("custom-global.conf");
        if (kind.startsWith("parent")) {
            Files.createSymbolicLink(directoryAlias, Files.createDirectory(physical.getParent().resolve("nested")));
            configured = directoryAlias.resolve("../custom-global.conf");
            Files.writeString(unrelated, ignored);
        }
        fixture.env.put("GIT_CONFIG_GLOBAL", kind.equals("parent-relative") ? "directory-alias/../custom-global.conf"
            : kind.equals("relative") ? fixture.work.relativize(configured).toString() : configured.toString());
        var service = new GitCliRepositoryService("git", fixture.env, java.time.Duration.ofSeconds(15), 8 * 1024 * 1024, 65536, 5000);
        byte[] repositoryConfig = Files.readAllBytes(target), index = Files.readAllBytes(fixture.work.resolve(".git/index"));
        String head = fixture.head(fixture.work);
        var before = assertInstanceOf(RepositoryIdentity.Ready.class, service.identity(fixture.work.toUri().toString(),
            RepositoryIdentity.Scope.GLOBAL, () -> false)).snapshot();
        assertEquals(newConfig ? "" : "Original", before.name());
        var change = new RepositoryIdentity.Change(before, "Configured Author", "configured@example.invalid");
        var result = service.write(change, RepositoryOperation.Monitor.NONE, () -> false);
        assertTrue(result.succeeded(), result.message()); assertTrue(service.checkWrite(change, result.token()).succeeded());
        assertEquals("Configured Author\n", fixture.git(fixture.work, "config", "--global", "--get", "user.name"));
        assertEquals("configured@example.invalid\n", fixture.git(fixture.work, "config", "--global", "--get", "user.email"));
        if (!newConfig) assertTrue(Files.readString(physical).contains("value = retained"));
        if (kind.equals("symbolic")) { assertTrue(Files.isSymbolicLink(configured)); assertEquals(physical, configured.toRealPath()); }
        if (kind.startsWith("parent")) {
            assertTrue(Files.isSymbolicLink(directoryAlias)); assertEquals(physical, configured.toRealPath());
            assertEquals(ignored, Files.readString(unrelated));
        }
        assertEquals(ignored, Files.readString(homeConfig)); assertEquals(ignored, Files.readString(xdgConfig));
        assertArrayEquals(repositoryConfig, Files.readAllBytes(target)); assertArrayEquals(index, Files.readAllBytes(fixture.work.resolve(".git/index")));
        assertEquals(head, fixture.head(fixture.work));
    }
}
