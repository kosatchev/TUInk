package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.files.jvm.FileAccessAttributes;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.LINUX)
class FileAccessAttributesTest {
    @TempDir Path root;
    private static final byte[] ACCESS = "system.posix_acl_access\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DEFAULT = "system.posix_acl_default\0".getBytes(StandardCharsets.US_ASCII);

    private byte[] named(int permission) {
        var out = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).putInt(2);
        entry(out,1,7,-1);entry(out,2,permission,65534);entry(out,4,5,-1);entry(out,16,5,-1);entry(out,32,0,-1);
        return out.array();
    }
    private void entry(ByteBuffer out,int tag,int permissions,int id) { out.putShort((short)tag).putShort((short)permissions).putInt(id); }
    private void acl(Path path,byte[] name,byte[] value) throws Exception {
        assertEquals(0,LinuxXattrServices.set(LinuxFileAcl.nativePath(path),name,value));
    }
    private byte[] acl(Path path,byte[] name) throws Exception {
        byte[] value=new byte[256];int length=LinuxXattrServices.get(LinuxFileAcl.nativePath(path),name,value);
        assertTrue(length>0);return java.util.Arrays.copyOf(value,length);
    }

    @Test void directoryAccessAndDefaultAclsAreBothCapturedAppliedAndVerified() throws Exception {
        Path source=Files.createDirectory(root.resolve("source")),target=Files.createDirectory(root.resolve("target"));
        acl(source,ACCESS,named(0));acl(source,DEFAULT,named(0));
        acl(target,ACCESS,named(5));acl(target,DEFAULT,named(5));
        var policy=FileAccessAttributes.read(source);policy.apply(target);
        assertArrayEquals(named(0),acl(target,ACCESS));assertArrayEquals(named(0),acl(target,DEFAULT));
        assertEquals(policy,FileAccessAttributes.read(target));
        acl(target,DEFAULT,named(5));
        assertNotEquals(policy.signature(),FileAccessAttributes.read(target).signature());
    }

    @Test void anAbsentAclMustRemoveInheritedNamedEntriesBeforeRestoringModeBits() throws Exception {
        Path source=Files.createDirectory(root.resolve("source")),target=Files.createDirectory(root.resolve("target"));
        Files.setPosixFilePermissions(source,PosixFilePermissions.fromString("rwxr-x---"));
        acl(target,ACCESS,named(5));acl(target,DEFAULT,named(5));
        var policy=FileAccessAttributes.read(source);policy.apply(target);
        assertEquals(-61,LinuxXattrServices.get(LinuxFileAcl.nativePath(target),ACCESS,null));
        assertEquals(-61,LinuxXattrServices.get(LinuxFileAcl.nativePath(target),DEFAULT,null));
        assertEquals(policy,FileAccessAttributes.read(target));
    }

    @Test void specialUnixBitsBelongToTheAccessPolicy() throws Exception {
        Path source=Files.createDirectory(root.resolve("source")),target=Files.createDirectory(root.resolve("target"));
        Files.setAttribute(source,"unix:mode",02770);
        var policy=FileAccessAttributes.read(source);policy.apply(target);
        assertEquals(02770,(int)Files.getAttribute(target,"unix:mode")&07777);
        Files.setAttribute(target,"unix:mode",0770);
        assertNotEquals(policy.signature(),FileAccessAttributes.read(target).signature());
    }
    @Test void aSymbolicLinkCannotRedirectAnAccessPolicyReadOrWrite() throws Exception {
        Path source=Files.writeString(root.resolve("source"),"source"),target=Files.writeString(root.resolve("target"),"target");
        Path link=Files.createSymbolicLink(root.resolve("link"),target);
        var original=FileAccessAttributes.read(target);
        assertThrows(java.io.IOException.class,()->FileAccessAttributes.read(link));
        var policy=FileAccessAttributes.read(source);
        assertThrows(java.io.IOException.class,()->policy.apply(link));
        assertEquals(original,FileAccessAttributes.read(target));
    }
}
