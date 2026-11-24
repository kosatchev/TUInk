package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Git itself is the oracle for stash trees, index contents and subsequent restoration. */
class GitStashScopeContractTest {
    @TempDir Path root;
    static Stream<Arguments> combinations() {
        var result = new ArrayList<Arguments>();
        for (boolean untracked : List.of(false, true)) for (boolean keep : List.of(false, true))
            for (String other : List.of("staged", "both", "added", "deleted", "renamed")) result.add(Arguments.of(untracked, keep, other));
        return result.stream();
    }
    private GitStashTest fixture() throws Exception {
        var t = new GitStashTest(); t.root = root; t.fixture();
        t.file("other.txt", "base other\n"); t.git("add", "."); t.git("commit", "-m", "OTHER BASE"); return t;
    }
    static Stream<Arguments> outsideChanges() {
        return Stream.of(Action.APPLY, Action.APPLY_DROP, Action.BRANCH).flatMap(action ->
            Stream.of("bytes", "flags", "selected").map(change -> Arguments.of(action, change)));
    }
    @ParameterizedTest @MethodSource("outsideChanges")
    void anUnexpectedOutsideChangeDuringApplyRetainsTheRecoveryEntry(Action action, String change) throws Exception {
        var t=fixture(); t.file("file.txt", "saved work\n"); var entry=t.stash("recoverable");
        t.git("config", "core.hooksPath", t.f.work.resolve(".git/hooks").toString());
        Path hook=t.f.work.resolve(".git/hooks/post-index-change");
        String mutation=switch(change) {
            case "bytes" -> "printf 'outside hook edit\\n' > other.txt";
            case "selected" -> "printf 'unexpected selected edit\\n' > file.txt";
            default -> "GIT_INDEX_FILE=.git/index git -c core.hooksPath=/dev/null update-index --skip-worktree other.txt";
        };
        Files.writeString(hook, "#!/bin/sh\n" + mutation + "\n");
        assertTrue(hook.toFile().setExecutable(true));
        var result=t.write(t.plan(new Selection(t.catalog(), entry, action, "", List.of(), false, false, true, "recovered")));
        assertFalse(result.succeeded(), result.message()); assertEquals(RepositoryStage.Outcome.CHANGED, result.outcome());
        assertEquals(entry.objectId(), t.catalog().entries().getFirst().objectId());
        assertEquals(change.equals("selected") ? "unexpected selected edit\n" : "saved work\n", Files.readString(t.f.work.resolve("file.txt")));
        if(change.equals("bytes")) assertEquals("outside hook edit\n", Files.readString(t.f.work.resolve("other.txt")));
        else if(change.equals("flags")) assertTrue(t.git("ls-files", "-v", "--", "other.txt").startsWith("S "));
    }
    @Test void anApplyMergedWithANewerCommitCanStillDropItsEntry() throws Exception {
        var t=fixture();String base=String.join("\n",java.util.stream.IntStream.range(0,20).mapToObj(i->"line "+i).toList())+"\n";
        t.file("file.txt",base);t.git("add",".");t.git("commit","-m","MERGE BASE");
        t.file("file.txt",base.replace("line 1\n","saved 1\n"));var entry=t.stash("merge");
        t.file("file.txt",base.replace("line 18\n","newer 18\n"));t.git("commit","-am","NEWER");
        var result=t.write(t.plan(new Selection(t.catalog(),entry,Action.APPLY_DROP,"",List.of(),false,false,true,"")));
        assertTrue(result.succeeded(),result.message());assertTrue(t.catalog().entries().isEmpty());
        assertEquals(base.replace("line 1\n","saved 1\n").replace("line 18\n","newer 18\n"),Files.readString(t.f.work.resolve("file.txt")));
    }
    @ParameterizedTest @ValueSource(strings={"--skip-worktree", "--assume-unchanged"})
    void indexFlagsChangedAfterReviewRefuseTheWrite(String flag) throws Exception {
        var t=fixture(); t.file("file.txt", "reviewed\n");
        var plan=t.plan(new Selection(t.catalog(), null, Action.CREATE, "scope", List.of(t.path("file.txt")), false, false, false, "", false));
        t.git("update-index", flag, "other.txt"); byte[] index=Files.readAllBytes(t.f.work.resolve(".git/index"));
        var result=t.write(plan); assertFalse(result.succeeded()); assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());
        assertArrayEquals(index,Files.readAllBytes(t.f.work.resolve(".git/index"))); assertTrue(t.catalog().entries().isEmpty());
        assertEquals("reviewed\n",Files.readString(t.f.work.resolve("file.txt")));
    }
    @Test void hiddenOutsideBytesArePartOfReviewEvenWhenStatusOmitsThem() throws Exception {
        var t=fixture(); t.git("update-index", "--skip-worktree", "other.txt"); t.file("other.txt", "hidden before\n"); t.file("file.txt", "reviewed\n");
        var plan=t.plan(new Selection(t.catalog(), null, Action.CREATE, "scope", List.of(t.path("file.txt")), false, false, false, "", false));
        t.file("other.txt", "hidden later\n"); var result=t.write(plan);
        assertFalse(result.succeeded()); assertTrue(t.catalog().entries().isEmpty());
        assertEquals("hidden later\n",Files.readString(t.f.work.resolve("other.txt")));
    }
    @Test void unrelatedRawNamesAndIndexFlagsSurviveScopedCleanup() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar=='/');
        var t=fixture();Path raw=Path.of(java.net.URI.create(t.f.work.toUri()+"raw-%FF"));Files.writeString(raw,"base\n");t.git("add",".");t.git("commit","-m","RAW BASE");
        Files.writeString(raw,"unselected raw work\n");t.git("update-index","--skip-worktree","other.txt");t.file("other.txt","unselected hidden work\n");t.file("file.txt","selected work\n");
        String flags=t.git("ls-files","-v","--","other.txt"),index=t.git("ls-files","--stage");
        var result=t.write(t.plan(new Selection(t.catalog(),null,Action.CREATE,"scope",List.of(t.path("file.txt")),false,false,false,"",false)));
        assertTrue(result.succeeded(),result.message());assertEquals(flags,t.git("ls-files","-v","--","other.txt"));
        assertEquals("unselected raw work\n",Files.readString(raw));assertEquals("unselected hidden work\n",Files.readString(t.f.work.resolve("other.txt")));
        assertEquals(index,t.git("ls-files","--stage"));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void rawSymlinkTargetSurvivesCreateAndApplyExactly(boolean tracked) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar=='/');
        var t=fixture();Path file=t.f.work.resolve("selected");
        if(tracked){Files.createSymbolicLink(file,Path.of("base"));t.git("add","selected");t.git("commit","-m","BASE LINK");Files.delete(file);}
        Path target=Path.of(java.net.URI.create(t.f.work.toUri()+"raw-%FF-target")).getFileName();Files.createSymbolicLink(file,target);
        var result=t.write(t.plan(new Selection(t.catalog(),null,Action.CREATE,"raw",List.of(t.path("selected")),true,false,false,"",false)));
        assertTrue(result.succeeded(),result.message());
        var applied=t.write(t.plan(new Selection(t.catalog(),t.catalog().entries().getFirst(),Action.APPLY_DROP,"",List.of(),false,false,true,"")));
        assertTrue(applied.succeeded(),applied.message());assertTrue(t.catalog().entries().isEmpty());
        assertTrue(Files.isSymbolicLink(file));assertEquals(target,Files.readSymbolicLink(file));
    }
    @Test void anUntrackedLinkEmulatedAsTextStillVerifiesItsRawTargetBeforeDrop() throws Exception {
        var t=fixture();t.file(".gitattributes","selected text\n");t.git("add",".");t.git("commit","-m","LINK ATTRIBUTES");
        Path file=t.f.work.resolve("selected"),target=Path.of("first\r\nsecond");Files.createSymbolicLink(file,target);
        var created=t.write(t.plan(new Selection(t.catalog(),null,Action.CREATE,"link",List.of(t.path("selected")),true,false,false,"",false)));
        assertTrue(created.succeeded(),created.message());t.git("config","core.symlinks","false");
        var applied=t.write(t.plan(new Selection(t.catalog(),t.catalog().entries().getFirst(),Action.APPLY_DROP,"",List.of(),false,false,true,"")));
        assertTrue(applied.succeeded(),applied.message());assertTrue(t.catalog().entries().isEmpty());assertFalse(Files.isSymbolicLink(file));
        assertArrayEquals(target.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),Files.readAllBytes(file));
    }
    @Test void aSymlinkEmulatedAsAFileKeepsItsTypeInTheStashTree() throws Exception {
        var t=fixture();Path file=t.f.work.resolve("selected");Files.createSymbolicLink(file,Path.of("base"));t.git("add","selected");t.git("commit","-m","BASE LINK");
        t.git("config","core.symlinks","false");Files.delete(file);Files.writeString(file,"changed-target");
        var result=t.write(t.plan(new Selection(t.catalog(),null,Action.CREATE,"emulated",List.of(t.path("selected")),false,false,false,"",false)));
        assertTrue(result.succeeded(),result.message());assertTrue(t.git("ls-tree",result.objectId(),"--","selected").startsWith("120000 "));
        t.git("config","core.symlinks","true");t.git("reset","--hard","HEAD");t.git("stash","apply",result.objectId());
        assertTrue(Files.isSymbolicLink(file));assertEquals(Path.of("changed-target"),Files.readSymbolicLink(file));
    }
    @Test void newFileModeUsesGitConfigurationAndIntentToAddIsExplicitlyUnsupported() throws Exception {
        var t=fixture();t.file("selected","new executable\n");t.f.work.resolve("selected").toFile().setExecutable(true);t.git("config","core.filemode","false");
        var result=t.write(t.plan(new Selection(t.catalog(),null,Action.CREATE,"mode",List.of(t.path("selected")),true,false,false,"",false)));
        assertTrue(result.succeeded(),result.message());assertTrue(t.git("ls-tree",result.objectId()+"^3","--","selected").startsWith("100644 "));
        t.file("intent","unstaged addition\n");t.git("add","-N","intent");String index=t.git("ls-files","--stage");int entries=t.catalog().entries().size();
        var refused=t.f.service.prepareStash(new Selection(t.catalog(),null,Action.CREATE,"intent",List.of(t.path("intent")),false,false,false,"",false),()->false);
        assertInstanceOf(Failure.class,refused);assertEquals(index,t.git("ls-files","--stage"));assertEquals(entries,t.catalog().entries().size());
        assertEquals("unstaged addition\n",Files.readString(t.f.work.resolve("intent")));
    }
    @ParameterizedTest @MethodSource("combinations")
    void selectedScopeOwnsEverySavedTreeAndKeepsUnselectedIndexAndFiles(boolean untracked, boolean keep, String other) throws Exception {
        var t = fixture(); String selected = untracked ? "new.txt" : "file.txt";
        t.file(selected, "selected working\n");
        if (!untracked) { t.git("add", selected); t.file(selected, "selected working after index\n"); }
        switch (other) {
            case "staged", "both" -> { t.file("other.txt", "other index\n"); t.git("add", "other.txt"); if (other.equals("both")) t.file("other.txt", "other working\n"); }
            case "added" -> { t.file("other-added.txt", "other added\n"); t.git("add", "other-added.txt"); }
            case "deleted" -> t.git("rm", "other.txt");
            case "renamed" -> t.git("mv", "other.txt", "other-renamed.txt");
        }
        var before = working(t); String beforeIndex = outsideIndex(t, selected);
        byte[] index = Files.readAllBytes(t.f.work.resolve(".git/index"));
        var plan = t.plan(new Selection(t.catalog(), null, Action.CREATE, "scoped", List.of(t.path(selected)), true, keep, false, "", false));
        assertArrayEquals(index, Files.readAllBytes(t.f.work.resolve(".git/index")), "Review must not update index bytes");
        var created = t.write(plan); assertTrue(created.succeeded(), created.message());
        if (keep) assertArrayEquals(index, Files.readAllBytes(t.f.work.resolve(".git/index")), "Stash keep-index must preserve index bytes");
        assertEquals(beforeIndex, outsideIndex(t, selected));
        var after = working(t); before.remove(selected); after.remove(selected); assertEquals(before, after);
        if (keep) assertArrayEquals(index, Files.readAllBytes(t.f.work.resolve(".git/index")));
        String oid = created.objectId();
        for (String tree : List.of(oid + "^2", oid)) {
            var changed = t.git("diff-tree", "--no-renames", "--no-commit-id", "--name-only", "-r", oid + "^1", tree).lines().toList();
            assertTrue(changed.stream().allMatch(selected::equals), changed.toString());
        }
        for (boolean restore : List.of(false, true)) {
            t.git("reset", "--hard", "HEAD"); t.git("clean", "-fd");
            var entry = t.catalog().entries().getFirst();
            var applied = t.write(t.plan(new Selection(t.catalog(), entry, Action.APPLY, "", List.of(), false, false, restore, "")));
            assertTrue(applied.succeeded(), applied.message());
            assertEquals("base other\n", Files.readString(t.f.work.resolve("other.txt")));
            assertFalse(Files.exists(t.f.work.resolve("other-added.txt"))); assertFalse(Files.exists(t.f.work.resolve("other-renamed.txt")));
            assertEquals(untracked ? "selected working\n" : "selected working after index\n", Files.readString(t.f.work.resolve(selected)));
        }
    }
    @Test void cancellationDuringCandidatePreparationDoesNotPublishOrCleanFiles() throws Exception {
        var t = fixture(); t.file("file.txt", "unique saved input\n");
        var plan = t.plan(new Selection(t.catalog(), null, Action.CREATE, "cancel", List.of(t.path("file.txt")), false, false, false, ""));
        var stop = new java.util.concurrent.atomic.AtomicBoolean(); byte[] index = Files.readAllBytes(t.f.work.resolve(".git/index"));
        var monitor = new RepositoryOperation.Monitor() {
            @Override public void output(RepositoryOperation.Stream stream, byte[] data, int offset, int length) {
                if (stream == RepositoryOperation.Stream.STDOUT && length > 0) stop.set(true);
            }
        };
        var result = t.f.service.write(plan, monitor, stop::get);
        assertFalse(result.succeeded()); assertTrue(t.catalog().entries().isEmpty());
        assertEquals("unique saved input\n", Files.readString(t.f.work.resolve("file.txt")));
        assertArrayEquals(index, Files.readAllBytes(t.f.work.resolve(".git/index")));
        assertFalse(Files.exists(t.f.work.resolve(".git/index.lock")));
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void defaultMessageRetainsTheOriginBranchInTheCatalog(boolean detached) throws Exception {
        var t = fixture(); if (detached) t.git("checkout", "--detach", "HEAD");
        t.file("file.txt", "saved work\n");
        var result = t.write(t.plan(new Selection(t.catalog(), null, Action.CREATE, "", List.of(t.path("file.txt")), false, false, false, "", false)));
        assertTrue(result.succeeded(), result.message());
        var entry = t.catalog().entries().getFirst();
        assertEquals(detached ? "(no branch)" : "main", entry.branch());
        assertEquals(result.objectId(), entry.objectId());
    }
    @Test void selectingARenamedFileReviewsAndStashesBothEndpoints() throws Exception {
        var t = fixture(); t.git("mv", "file.txt", "renamed.txt"); t.file("renamed.txt", "renamed working\n");
        var plan = t.plan(new Selection(t.catalog(), null, Action.CREATE, "rename", List.of(t.path("renamed.txt")), false, false, false, "", false));
        assertEquals(Set.of(t.path("file.txt"), t.path("renamed.txt")), new HashSet<>(plan.paths()));
        var result = t.write(plan); assertTrue(result.succeeded(), result.message());
        assertEquals("base\n", Files.readString(t.f.work.resolve("file.txt"))); assertFalse(Files.exists(t.f.work.resolve("renamed.txt")));
        var entry = t.catalog().entries().getFirst();
        assertTrue(t.write(t.plan(new Selection(t.catalog(), entry, Action.APPLY, "", List.of(), false, false, true, ""))).succeeded());
        assertFalse(Files.exists(t.f.work.resolve("file.txt"))); assertEquals("renamed working\n", Files.readString(t.f.work.resolve("renamed.txt")));
    }
    @Test void anUnchangedRawTrackedNameDoesNotEnterTheSelectedStash() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar == '/');
        var t = fixture(); Path raw = Path.of(java.net.URI.create(t.f.work.toUri().toASCIIString() + "raw-%FF.txt"));
        Files.writeString(raw, "unrelated raw name\n"); t.git("add", "."); t.git("commit", "-m", "RAW NAME");
        t.file("file.txt", "selected\n");
        var result = t.write(t.plan(new Selection(t.catalog(), null, Action.CREATE, "scope", List.of(t.path("file.txt")), false, false, false, "", false)));
        assertTrue(result.succeeded(), result.message()); assertEquals("unrelated raw name\n", Files.readString(raw));
        assertEquals("file.txt", t.git("diff-tree", "--no-commit-id", "--name-only", "-r", result.objectId() + "^1", result.objectId()).strip());
    }
    @Test void aHookChangingAnUnselectedCleanFileCannotClaimTheReviewedResult() throws Exception {
        var t = fixture(); t.file("file.txt", "selected work\n");
        Path hooks = Files.createDirectory(root.resolve("hooks")), hook = hooks.resolve("post-index-change");
        Files.writeString(hook, "#!/bin/sh\nprintf 'hook changed data\\n' > other.txt\n"); assertTrue(hook.toFile().setExecutable(true));
        t.git("config", "core.hooksPath", hooks.toString());
        var result = t.write(t.plan(new Selection(t.catalog(), null, Action.CREATE, "hook", List.of(t.path("file.txt")), false, false, false, "", false)));
        assertFalse(result.succeeded()); assertEquals(RepositoryStage.Outcome.CHANGED, result.outcome());
        assertEquals(1, t.catalog().entries().size()); assertFalse(result.objectId().isEmpty());
        assertEquals("selected work\n", t.git("show", result.objectId() + ":file.txt"));
        assertEquals("hook changed data\n", Files.readString(t.f.work.resolve("other.txt")));
    }
    private static String outsideIndex(GitStashTest t, String selected) throws Exception {
        return String.join("\n", t.git("ls-files", "--stage", "-z").lines().flatMap(line -> Arrays.stream(line.split("\0")))
            .filter(line -> !line.endsWith("\t" + selected)).toList());
    }
    private static Map<String, String> working(GitStashTest t) throws Exception {
        var result = new TreeMap<String, String>();
        try (var walk = Files.walk(t.f.work)) {
            for (var path : walk.filter(path -> !path.startsWith(t.f.work.resolve(".git")) && Files.isRegularFile(path)).toList())
                result.put(t.f.work.relativize(path).toString(), Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
        }
        return result;
    }
}
