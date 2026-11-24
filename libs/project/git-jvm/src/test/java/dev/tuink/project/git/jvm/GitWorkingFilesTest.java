package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GitWorkingFilesTest {
    @TempDir Path root;
    private GitStashTest t;
    @BeforeEach void fixture() throws Exception { t = new GitStashTest(); t.root = root; t.fixture(); }
    private GitReadContext read() {
        return new GitReadContext(new GitProcess("git", t.f.env, 8*1024*1024, 65536), Duration.ofSeconds(15).toNanos(), t.f.context().location(), () -> false);
    }
    private Path rawTarget(String hex) { return Path.of(java.net.URI.create(t.f.work.toUri() + "target-%" + hex)).getFileName(); }
    @Test void aReadCaptureRetainsRawLinkBytesWithoutPublishingObjectsIndexOrFiles() throws Exception {
        Assumptions.assumeTrue(java.io.File.separatorChar == '/');
        Path target = rawTarget("FF"), link = t.f.work.resolve("selected"); Files.createSymbolicLink(link, target);
        byte[] expected = new byte[]{'t','a','r','g','e','t','-',(byte)0xff};
        byte[] index = Files.readAllBytes(t.f.work.resolve(".git/index")); String objects = t.git("count-objects", "-v");
        try (var capture = new GitWorkingFiles.Snapshot(read())) {
            var entry = capture.capture(List.of(t.path("selected")), 1024, 1024).get(t.path("selected"));
            assertEquals("120000", entry.mode()); assertArrayEquals(expected, capture.bytes(entry, 1024));
        }
        assertEquals(objects, t.git("count-objects", "-v")); assertArrayEquals(index, Files.readAllBytes(t.f.work.resolve(".git/index")));
        assertEquals(target, Files.readSymbolicLink(link));
    }
    @Test void fingerprintsDistinguishRawTargetsThatHaveTheSameDisplayString() throws Exception {
        Assumptions.assumeTrue(java.io.File.separatorChar == '/');
        Path a = rawTarget("FF"), b = rawTarget("FE"), link = t.f.work.resolve("selected");
        assertEquals(a.toString(), b.toString()); assertNotEquals(a,b);
        Files.createSymbolicLink(link,a); String first = GitWorkingFiles.version(read(),List.of(t.path("selected")),1024);
        Files.delete(link); Files.createSymbolicLink(link,b); String second = GitWorkingFiles.version(read(),List.of(t.path("selected")),1024);
        assertNotEquals(first,second);
    }
    @Test void binaryContentsCannotImpersonateTheNextFileBoundary() throws Exception {
        var names=List.of(t.path("a"),t.path("b"));Path a=t.f.work.resolve("a"),b=t.f.work.resolve("b");
        byte[] boundary=new byte[]{0,'b',0,'F',0};
        Files.write(a,new byte[0]);Files.write(b,boundary);String first=GitWorkingFiles.version(read(),names,1024);
        Files.write(a,boundary);Files.write(b,new byte[0]);String second=GitWorkingFiles.version(read(),names,1024);
        assertNotEquals(first,second,"Moving bytes between two files must change their combined identity");
    }
    @ParameterizedTest @CsvSource({"true,true,rwxr-xr-x,100755", "true,true,rw-r-xr--,100644", "false,true,rwxr-xr-x,100644", "false,false,rwxr-xr-x,100644"})
    void nativeModeAgreesWithGitAndItsConfiguration(boolean filemode, boolean tracked, String permissions, String mode) throws Exception {
        String name = tracked ? "file.txt" : "new.txt"; Path file = t.f.work.resolve(name); Files.writeString(file,"working bytes\n");
        Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString(permissions)); t.git("config","core.filemode",Boolean.toString(filemode));
        t.git("add",name); String expected = t.git("ls-files","--stage","--",name).strip(); t.git("reset","HEAD","--",name);
        try (var capture = new GitWorkingFiles.Snapshot(read())) {
            var entry = capture.capture(List.of(t.path(name)),1024,1024).get(t.path(name));
            assertEquals(mode,entry.mode()); assertEquals(expected.split(" ")[1],entry.object());
        }
    }
    @Test void emulatedSymlinkKeepsItsGitTypeAndSeparatesRawBytesFromNativeConversions() throws Exception {
        Path file = t.f.work.resolve("selected"); Files.createSymbolicLink(file,Path.of("base")); t.git("add","selected"); t.git("commit","-m","LINK");
        t.git("config","core.symlinks","false"); t.git("config","core.filemode","false");
        Files.delete(file); byte[] expected = "changed\r\ntarget".getBytes(java.nio.charset.StandardCharsets.UTF_8); Files.write(file,expected);
        Files.writeString(t.f.work.resolve(".gitattributes"),"selected text\n");
        t.git("add","selected");String expectedObject=t.git("rev-parse",":selected").strip();
        byte[] canonical=t.git("show",":selected").getBytes(java.nio.charset.StandardCharsets.UTF_8);t.git("reset","HEAD","--","selected");
        try (var capture = new GitWorkingFiles.Snapshot(read())) {
            var entry = capture.capture(List.of(t.path("selected")),1024,1024).get(t.path("selected"));
            assertEquals("120000",entry.mode());assertEquals(expectedObject,entry.object());
            assertArrayEquals(canonical,capture.bytes(entry,1024));assertArrayEquals(expected,capture.raw(t.path("selected"),entry,1024));
        }
        assertArrayEquals(expected,Files.readAllBytes(file));
    }
    @Test void cancelledCaptureAndUnsupportedEntryCannotTouchTheRealIndex() throws Exception {
        Files.createDirectory(t.f.work.resolve("selected")); byte[] index = Files.readAllBytes(t.f.work.resolve(".git/index"));
        try (var capture = new GitWorkingFiles.Snapshot(read())) {
            assertThrows(java.io.IOException.class, () -> capture.capture(List.of(t.path("selected")),1024,1024));
        }
        assertArrayEquals(index,Files.readAllBytes(t.f.work.resolve(".git/index")));
        var cancelled = new GitReadContext(new GitProcess("git",t.f.env,1024*1024,65536),Duration.ofSeconds(15).toNanos(),t.f.context().location(),()->true);
        assertThrows(InterruptedException.class,()->new GitWorkingFiles.Snapshot(cancelled));
        assertArrayEquals(index,Files.readAllBytes(t.f.work.resolve(".git/index")));
    }
    @Test void flagsOnASelectedFileAreClearedOnlyInTheOwnedIndex() throws Exception {
        t.git("update-index","--skip-worktree","file.txt"); t.file("file.txt","saved despite flag\n");
        byte[] before = Files.readAllBytes(t.f.work.resolve(".git/index"));
        try (var capture = new GitWorkingFiles.Snapshot(read())) {
            var entry = capture.capture(List.of(t.path("file.txt")),1024,1024).get(t.path("file.txt"));
            assertEquals("saved despite flag\n",new String(capture.bytes(entry,1024),java.nio.charset.StandardCharsets.UTF_8));
        }
        assertArrayEquals(before,Files.readAllBytes(t.f.work.resolve(".git/index")));
    }
}
