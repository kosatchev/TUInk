package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class GitPatchTest {
    @TempDir Path root;
    GitCliRepositoryService service;
    void init(String original) throws Exception {
        git("init", "-q"); git("config", "core.autocrlf", "false");
        Files.writeString(root.resolve("file"), original); Files.writeString(root.resolve("other"), "other\n");
        git("add", "."); git("commit", "-qm", "base");
        var env = new HashMap<>(System.getenv()); env.put("GIT_CONFIG_NOSYSTEM", "1"); env.put("GIT_CONFIG_GLOBAL", root.resolve("no-config").toString());
        service = new GitCliRepositoryService("git", env, Duration.ofSeconds(15), 4*1024*1024, 65536, 5000);
    }
    RepositoryComparison.Snapshot diff(boolean staged) {
        var state = assertInstanceOf(RepositoryService.Ready.class, service.status(root.toUri().toString(), () -> false)).snapshot();
        var entry = state.entries().stream().filter(e -> e.path().utf8().orElse("").equals("file")).findFirst().orElseThrow();
        return assertInstanceOf(RepositoryComparison.Ready.class, service.compare(new RepositoryComparison.Request(state.location(), state.head(), entry,
            staged ? RepositoryComparison.Kind.STAGED : RepositoryComparison.Kind.UNSTAGED), () -> false)).snapshot();
    }
    RepositoryPatch.Request patch(RepositoryComparison.Snapshot diff, RepositoryPatch.Action action, Predicate<dev.tuink.editor.diff.TextComparison.Row> select) {
        var rows = new ArrayList<Integer>();
        for (int i=0;i<diff.rows().size();i++) if (select.test(diff.rows().get(i))) rows.add(i);
        return new RepositoryPatch.Request(diff, rows, action, false);
    }
    RepositoryWrite.Result write(RepositoryWrite.Request request) { return service.write(request, RepositoryOperation.Monitor.NONE, () -> false); }
    @ParameterizedTest @ValueSource(strings={"\n", "\r\n"})
    void partialReplacementCanBeCommittedAndRemainingChangesStaged(String eol) throws Exception {
        String original = "\ufeffone"+eol+"two"+eol+"three";
        init(original); String saved = "\ufeffONE"+eol+"two"+eol+"THREE";
        Files.writeString(root.resolve("file"), saved);
        Files.writeString(root.resolve("other"), "staged other\n"); git("add", "other"); byte[] other = git("show", ":other");
        var result=write(patch(diff(false), RepositoryPatch.Action.STAGE, r -> r.before()==0 && r.marker()=='-' || r.after()==0 && r.marker()=='+'));
        assertTrue(result.succeeded(),result.message());
        assertEquals("\ufeffONE"+eol+"two"+eol+"three", text(git("show", ":file")));
        assertEquals(saved, Files.readString(root.resolve("file"))); assertArrayEquals(other, git("show", ":other"));
        git("commit", "-qm", "partial"); assertEquals("\ufeffONE"+eol+"two"+eol+"three",text(git("show", "HEAD:file")));
        assertTrue(write(patch(diff(false), RepositoryPatch.Action.STAGE, r -> r.marker()=='+' || r.marker()=='-')).succeeded());
        assertEquals(saved, text(git("show", ":file")));
    }
    @Test void partialUnstagePreservesDiskAndOtherStagedLines() throws Exception {
        init("one\ntwo\nthree\n"); Files.writeString(root.resolve("file"), "ONE\ntwo\nTHREE\n"); git("add", "file");
        byte[] saved=Files.readAllBytes(root.resolve("file"));
        var result=write(patch(diff(true),RepositoryPatch.Action.UNSTAGE,r->r.before()==0 && r.marker()=='-' || r.after()==0 && r.marker()=='+'));
        assertTrue(result.succeeded(),result.message()); assertEquals("one\ntwo\nTHREE\n",text(git("show",":file")));
        assertArrayEquals(saved,Files.readAllBytes(root.resolve("file")));
    }
    @ParameterizedTest @ValueSource(strings={"disk","index","head","branch","attributes","autocrlf"})
    void staleOrConvertedInputsCannotPublish(String change) throws Exception {
        init("one\ntwo\n"); Files.writeString(root.resolve("file"), "ONE\ntwo\n");
        var request=patch(diff(false),RepositoryPatch.Action.STAGE,r->r.marker()=='+' || r.marker()=='-');
        switch(change) {
            case "disk" -> Files.writeString(root.resolve("file"), "external\n");
            case "index" -> git("add","file");
            case "head" -> git("commit","--allow-empty","-qm","external");
            case "branch" -> git("checkout","-qb","other");
            case "attributes" -> Files.writeString(root.resolve(".gitattributes"),"file text\n");
            case "autocrlf" -> git("config","core.autocrlf","true");
        }
        byte[] before=git("ls-files","--stage","-z"),disk=Files.readAllBytes(root.resolve("file"));
        var result=write(request); assertFalse(result.succeeded(),result.message());
        assertArrayEquals(before,git("ls-files","--stage","-z")); assertArrayEquals(disk,Files.readAllBytes(root.resolve("file")));
        assertFalse(Files.exists(root.resolve(".git/index.lock")));
    }
    @Test void partialRestorePreservesIndexAndNeighbourChanges() throws Exception {
        init("one\ntwo\nthree\n"); Files.writeString(root.resolve("file"),"ONE\ntwo\nTHREE\n"); byte[] index=Files.readAllBytes(root.resolve(".git/index"));
        var result=write(patch(diff(false),RepositoryPatch.Action.RESTORE,r->r.before()==0 && r.marker()=='-' || r.after()==0 && r.marker()=='+'));
        assertTrue(result.succeeded(),result.message()); assertEquals("one\ntwo\nTHREE\n",Files.readString(root.resolve("file")));
        assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
    }
    @Test void wholeRestoreUsesSelectedSourceAndNeverChangesIndex() throws Exception {
        init("head\r\n"); Files.writeString(root.resolve("file"),"index\r\n"); git("add","file"); Files.writeString(root.resolve("file"),"working\n");
        byte[] index=Files.readAllBytes(root.resolve(".git/index"));
        var file=diff(false).request();
        for (var source:List.of(RepositoryRestore.Source.INDEX,RepositoryRestore.Source.HEAD)) {
            var request=assertInstanceOf(RepositoryRestore.Ready.class,service.prepareRestore(file,source,"","",()->false)).request();
            var result=write(request); assertTrue(result.succeeded(),result.message());
            assertEquals(source==RepositoryRestore.Source.INDEX?"index\r\n":"head\r\n",Files.readString(root.resolve("file")));
            assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
        }
    }
    @Test void staleRestoreCannotOverwriteAnExternalReplacement() throws Exception {
        init("head\n"); Files.writeString(root.resolve("file"),"working\n"); var file=diff(false).request();
        var request=assertInstanceOf(RepositoryRestore.Ready.class,service.prepareRestore(file,RepositoryRestore.Source.HEAD,"","",()->false)).request();
        Files.writeString(root.resolve("file"),"external\n"); assertFalse(write(request).succeeded());
        assertEquals("external\n",Files.readString(root.resolve("file")));
    }
    @ParameterizedTest
    @CsvSource({"INDEX,rw-r--r--,rwxr--r--", "HEAD,rwxr--r--,rw-r--r--",
                "COMMIT,rw-r--r--,rw-r-xr--", "HEAD,rw-r--r--,rw-r--r-x"})
    void wholeRestoreRequiresTheReviewedExecuteBits(String source, String before, String after) throws Exception {
        init("base\n");
        Path file = root.resolve("file");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        git("config", "core.filemode", "false");
        Files.writeString(file, "working\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(before));
        String oid = text(git("rev-parse", "HEAD:file")).strip();
        var request = assertInstanceOf(RepositoryRestore.Ready.class, service.prepareRestore(diff(false).request(),
            RepositoryRestore.Source.valueOf(source), oid, "100644", () -> false)).request();
        byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(after));
        var result = write(request);
        assertFalse(result.succeeded(), result.message());
        assertEquals(RepositoryStage.Outcome.CHANGED, result.outcome());
        assertEquals("working\n", Files.readString(file));
        assertEquals(PosixFilePermissions.fromString(after), Files.getPosixFilePermissions(file));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
    }

    @Test void wholeRestoreChecksExecuteBitsAgainBeforePublication() throws Exception {
        init("base\n");
        Path file = root.resolve("file");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        Files.writeString(file, "working\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        var request = assertInstanceOf(RepositoryRestore.Ready.class, service.prepareRestore(diff(false).request(),
            RepositoryRestore.Source.HEAD, "", "", () -> false)).request();
        var late = PosixFilePermissions.fromString("rw-r-xr--");
        var result = service.write(request, new RepositoryOperation.Monitor() {
            @Override public void output(RepositoryOperation.Stream stream, byte[] bytes, int offset, int length) {
                if (!new String(bytes, offset, length, StandardCharsets.UTF_8).startsWith("Prepared Git change ")) return;
                assertDoesNotThrow(() -> Files.setPosixFilePermissions(file, late));
            }
        }, () -> false);
        assertFalse(result.succeeded(), result.message());
        assertEquals(late, Files.getPosixFilePermissions(file));
        assertEquals("working\n", Files.readString(file));
        assertFalse(Files.exists(root.resolve(".git/index.lock")));
        var reviewed = assertInstanceOf(RepositoryRestore.Ready.class, service.prepareRestore(diff(false).request(),
            RepositoryRestore.Source.HEAD, "", "", () -> false)).request();
        assertTrue(write(reviewed).succeeded());
        assertEquals("base\n", Files.readString(file));
        assertEquals(PosixFilePermissions.fromString("rw-r--r--"), Files.getPosixFilePermissions(file));
    }

    @Test void partialDeletionAndAdditionAreIndependentlyStageable() throws Exception {
        init("old one\nold two\nend\n");Files.writeString(root.resolve("file"),"new one\nnew two\nend\n");
        assertTrue(write(patch(diff(false),RepositoryPatch.Action.STAGE,r->r.marker()=='-'&&r.before()==0)).succeeded());
        assertEquals("old two\nend\n",text(git("show",":file")));
        assertTrue(write(patch(diff(false),RepositoryPatch.Action.STAGE,r->r.marker()=='+'&&r.text().equals("new one"))).succeeded());
        assertEquals("old two\nnew one\nend\n",text(git("show",":file")));
        assertTrue(write(patch(diff(false),RepositoryPatch.Action.STAGE,r->r.marker()=='+'||r.marker()=='-')).succeeded());
        assertEquals(Files.readString(root.resolve("file")),text(git("show",":file")));
    }
    @Test void limitedChromeAndNoFinalNewlineBoundarySelectionsCannotPublish() throws Exception {
        init("old");Files.writeString(root.resolve("file"),"new");var snapshot=diff(false);byte[] index=Files.readAllBytes(root.resolve(".git/index"));
        assertFalse(write(patch(snapshot,RepositoryPatch.Action.STAGE,r->r.marker()=='+')).succeeded());
        var limited=new RepositoryComparison.Snapshot(snapshot.request(),snapshot.version(),snapshot.rows(),snapshot.hunks(),snapshot.source(),true,"limited");
        assertFalse(write(patch(limited,RepositoryPatch.Action.STAGE,r->r.marker()=='+'||r.marker()=='-')).succeeded());
        assertFalse(write(patch(snapshot,RepositoryPatch.Action.STAGE,r->r.marker()=='h')).succeeded());
        assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
        assertTrue(write(patch(snapshot,RepositoryPatch.Action.STAGE,r->r.marker()=='+'||r.marker()=='-')).succeeded());
        assertEquals("new",text(git("show",":file")));
    }
    @Test void partialTextOperationsPreserveUnselectedFileModes() throws Exception {
        init("old\n");Files.writeString(root.resolve("file"),"new\n");
        var file=root.resolve("file");org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        var permissions=Files.getPosixFilePermissions(file);permissions.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);Files.setPosixFilePermissions(file,permissions);
        assertTrue(write(patch(diff(false),RepositoryPatch.Action.STAGE,r->r.marker()=='+'||r.marker()=='-')).succeeded());
        assertTrue(text(git("ls-files","--stage","file")).startsWith("100644 "));assertTrue(Files.getPosixFilePermissions(file).contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE));
        Files.writeString(file,"another\n");assertTrue(write(patch(diff(false),RepositoryPatch.Action.RESTORE,r->r.marker()=='+'||r.marker()=='-')).succeeded());
        assertEquals("new\n",Files.readString(file));assertTrue(Files.getPosixFilePermissions(file).contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE));
    }
    @Test void rawHistoricalContentAndRestoreKeepBomAndExactBytes() throws Exception {
        init("\ufefforiginal\r\nwithout final newline");var bytes=Files.readAllBytes(root.resolve("file"));Files.writeString(root.resolve("file"),"working\n");
        var request=assertInstanceOf(RepositoryRestore.Ready.class,service.prepareRestore(diff(false).request(),RepositoryRestore.Source.HEAD,"","",()->false)).request();
        assertArrayEquals(bytes,assertInstanceOf(RepositoryRestore.Content.class,service.restoreContent(request,()->false)).bytes());
        assertTrue(write(request).succeeded());assertArrayEquals(bytes,Files.readAllBytes(root.resolve("file")));
    }
    @Test void aNewFileHonoursCoreFilemodeFalseDuringPartialStage() throws Exception {
        init("old\n");Files.delete(root.resolve("file"));git("add","file");git("commit","-qm","delete");
        Files.writeString(root.resolve("file"),"first\nsecond\n");root.resolve("file").toFile().setExecutable(true);git("config","core.filemode","false");
        var request=patch(diff(false),RepositoryPatch.Action.STAGE,r->r.marker()=='+'&&r.after()==0);
        assertTrue(service.validatePatch(request,()->false).applicable());var result=write(request);assertTrue(result.succeeded(),result.message());
        assertEquals("first\n",text(git("show",":file")));assertTrue(text(git("ls-files","--stage","file")).startsWith("100644 "));
        assertEquals("first\nsecond\n",Files.readString(root.resolve("file")));
    }
    @Test void restoringAMissingFileUsesOrdinaryCreationPermissionsAndPreservesIndex() throws Exception {
        init("original\n");var control=Files.createFile(root.resolve("creation-permissions"));
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(control).supportsFileAttributeView("posix"));
        Files.delete(root.resolve("file"));var index=Files.readAllBytes(root.resolve(".git/index"));
        var request=assertInstanceOf(RepositoryRestore.Ready.class,service.prepareRestore(diff(false).request(),RepositoryRestore.Source.HEAD,"","",()->false)).request();
        var result=write(request);assertTrue(result.succeeded(),result.message());
        assertEquals(Files.getPosixFilePermissions(control),Files.getPosixFilePermissions(root.resolve("file")));
        assertEquals("original\n",Files.readString(root.resolve("file")));assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
    }
    @Test void restoringADeletedExecutableHunkRestoresItsIndexMode() throws Exception {
        init("executable\n");var file=root.resolve("file");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        var permissions=Files.getPosixFilePermissions(file);permissions.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);Files.setPosixFilePermissions(file,permissions);
        git("add","file");git("commit","-qm","executable");Files.delete(file);byte[] index=Files.readAllBytes(root.resolve(".git/index"));
        var result=write(patch(diff(false),RepositoryPatch.Action.RESTORE,r->r.marker()=='-'));assertTrue(result.succeeded(),result.message());
        assertEquals("executable\n",Files.readString(file));assertTrue(Files.getPosixFilePermissions(file).contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE));
        assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));assertEquals("",text(git("status","--porcelain","--","file")));
    }
    @Test void completeReversalOfAnAddedFileRemovesOnlyItsIndexEntry() throws Exception {
        init("base\n"); Files.delete(root.resolve("file")); git("add","file"); git("commit","-qm","remove");
        Files.writeString(root.resolve("file"),"new\nsecond\n"); git("add","file");
        var result=write(patch(diff(true),RepositoryPatch.Action.UNSTAGE,r->r.marker()=='+'));
        assertTrue(result.succeeded(),result.message()); assertEquals(0,git("ls-files","--stage","--","file").length);
        assertEquals("new\nsecond\n",Files.readString(root.resolve("file")));
    }
    private byte[] git(String... args) throws Exception {
        var command=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false")); command.addAll(List.of(args));
        var builder=new ProcessBuilder(command).directory(root.toFile()); builder.environment().keySet().removeIf(n->n.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-config").toString());
        var process=builder.start();byte[] out=process.getInputStream().readAllBytes(),err=process.getErrorStream().readAllBytes();
        assertTrue(process.waitFor(15,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),text(err));return out;
    }
    static String text(byte[] bytes){return new String(bytes,StandardCharsets.UTF_8);}
}
