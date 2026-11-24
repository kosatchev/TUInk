package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitDirectoryAttributesTest {
    @TempDir Path root;
    private GitWorktreesTest fixture() throws Exception {
        Assumptions.assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        var t = new GitWorktreesTest(); t.root = root; t.fixture(); return t;
    }
    private void mode(Path path, String value) throws Exception {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(value));
    }
    private String mode(Path path) throws Exception {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }
    @Test void movePreservesRootDirectoriesFilesAndDirectoryTimes() throws Exception {
        var t = fixture(); Path side = root.resolve("side"), moved = root.resolve("moved"); t.create(side, "side");
        Files.createDirectories(side.resolve("private/nested")); Files.writeString(side.resolve("private/nested/data"), "kept\n");
        t.f.git(side, "add", "."); t.f.git(side, "commit", "-m", "PRIVATE DATA");
        mode(side, "rwx------"); mode(side.resolve("private"), "rwx------");
        mode(side.resolve("private/nested/data"), "rw-r-----"); mode(side.resolve("private/nested"), "r-x------");
        FileTime time = FileTime.fromMillis(1_500_000_000_000L); Files.setLastModifiedTime(side.resolve("private/nested"), time);
        var result = t.write(t.plan(t.spec(RepositoryWorktrees.Action.MOVE, t.entry(side), moved, "", "")));
        assertTrue(result.succeeded(), result.message());
        assertEquals("rwx------", mode(moved)); assertEquals("rwx------", mode(moved.resolve("private")));
        assertEquals("r-x------", mode(moved.resolve("private/nested"))); assertEquals("rw-r-----", mode(moved.resolve("private/nested/data")));
        assertEquals(time, Files.getLastModifiedTime(moved.resolve("private/nested")));
        assertEquals("kept\n", Files.readString(moved.resolve("private/nested/data")));
        // JUnit's cleanup must be able to remove the intentionally read-only directory.
        mode(moved.resolve("private/nested"), "rwx------");
        try (var walk = Files.walk(t.f.work.resolve(".git/tuink/operations"))) {
            for (Path path : walk.filter(path -> path.endsWith("owned-worktree/private/nested")).toList()) mode(path, "rwx------");
        }
    }
    @Test void aPermissionChangeAfterMoveReviewRequiresAnotherReview() throws Exception {
        var t = fixture(); Path side = root.resolve("side"), moved = root.resolve("moved"); t.create(side, "side");
        var plan = t.plan(t.spec(RepositoryWorktrees.Action.MOVE, t.entry(side), moved, "", ""));
        mode(side, "rwx------");
        var result = t.write(plan); assertFalse(result.succeeded());
        assertTrue(Files.isDirectory(side)); assertFalse(Files.exists(moved)); assertEquals("rwx------", mode(side));
    }
    @Test void movePreservesLinuxAccessAndDefaultAclsAtTheRootAndInsideTheTree() throws Exception {
        Assumptions.assumeTrue(System.getProperty("os.name").equals("Linux"));
        var t=fixture();Path side=root.resolve("side"),moved=root.resolve("moved");t.create(side,"side");
        Files.createDirectory(side.resolve("private"));Files.writeString(side.resolve("private/data"),"kept\n");
        t.f.git(side,"add",".");t.f.git(side,"commit","-m","ACL DATA");
        var provider=new dev.tuink.storage.jvm.LinuxXattrProvider();
        var data=java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(2);
        for(int[] entry:new int[][]{{1,7,-1},{2,0,65534},{4,5,-1},{16,5,-1},{32,0,-1}})
            data.putShort((short)entry[0]).putShort((short)entry[1]).putInt(entry[2]);
        for(Path path:List.of(side,side.resolve("private"))) {
            byte[] raw=path.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);raw=Arrays.copyOf(raw,raw.length+1);
            for(String name:List.of("system.posix_acl_access\0","system.posix_acl_default\0"))
                assertEquals(0,provider.set(raw,name.getBytes(java.nio.charset.StandardCharsets.US_ASCII),data.array()));
        }
        var beforeRoot=dev.tuink.files.jvm.FileAccessAttributes.read(side);
        var beforeChild=dev.tuink.files.jvm.FileAccessAttributes.read(side.resolve("private"));
        var result=t.write(t.plan(t.spec(RepositoryWorktrees.Action.MOVE,t.entry(side),moved,"","")));
        assertTrue(result.succeeded(),result.message());
        assertEquals(beforeRoot,dev.tuink.files.jvm.FileAccessAttributes.read(moved));
        assertEquals(beforeChild,dev.tuink.files.jvm.FileAccessAttributes.read(moved.resolve("private")));
    }
    @Test void cloneIntoAnExistingEmptyDirectoryKeepsItsAccessPolicyAndBindsTheReceiptToIt() throws Exception {
        var t = fixture(); Path destination = Files.createDirectory(root.resolve("clone")); mode(destination, "rwx------");
        var request = new RepositoryNetwork.Creation(RepositoryNetwork.CreationKind.CLONE,
            destination.toUri().toString(), t.f.bare.toString(), "", false);
        var result = t.f.service.write(request, RepositoryOperation.Monitor.NONE, () -> false);
        assertTrue(result.succeeded(), result.message()); assertEquals("rwx------", mode(destination));
        assertTrue(t.f.service.checkWrite(request, result.token()).succeeded());
        mode(destination, "rwxr-xr-x");
        assertFalse(t.f.service.checkWrite(request, result.token()).succeeded());
    }
    @Test void aReservedDirectoryWithChangedPermissionsCannotReceiveOwnedFiles() throws Exception {
        fixture(); Path source = Files.createDirectory(root.resolve("owned")); Files.writeString(source.resolve("data"), "kept");
        Path target = root.resolve("reserved"); var reserved = GitOwnedDirectory.reserve(target, false);
        assertEquals("rwx------", mode(target)); mode(target, "rwxr-xr-x");
        assertThrows(java.io.IOException.class, reserved::requireCurrent);
        assertFalse(Files.exists(target.resolve("data"))); assertEquals("kept", Files.readString(source.resolve("data")));
    }
}
