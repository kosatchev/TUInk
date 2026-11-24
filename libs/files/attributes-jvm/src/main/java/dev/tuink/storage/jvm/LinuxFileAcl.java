package dev.tuink.storage.jvm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.Set;

/** Copies Linux POSIX access/default ACLs without invoking external programs. */
public final class LinuxFileAcl {
    private static final int MAX_ACL_BYTES = 65_536;
    private static final int ENODATA = 61;
    private static final int EOPNOTSUPP = 95;
    private static final byte[] ATTRIBUTE = "system.posix_acl_access\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DEFAULT_ATTRIBUTE = "system.posix_acl_default\0".getBytes(StandardCharsets.US_ASCII);
    private static final Access SYSTEM = new Access() {
        public int get(byte[] path, byte[] name, byte[] value) throws IOException {
            return LinuxXattrServices.get(path, name, value);
        }

        public int set(byte[] path, byte[] name, byte[] value) throws IOException {
            return LinuxXattrServices.set(path, name, value);
        }

        public int remove(byte[] path, byte[] name) throws IOException {
            return LinuxXattrServices.remove(path, name);
        }
    };

    private final byte[] accessAcl;
    private final byte[] defaultAcl;
    private final Set<PosixFilePermission> permissions;
    private final Access access;

    private LinuxFileAcl(byte[] accessAcl, byte[] defaultAcl, Set<PosixFilePermission> permissions, Access access) {
        this.accessAcl = accessAcl;
        this.defaultAcl = defaultAcl;
        this.permissions = permissions;
        this.access = access;
    }

    public static LinuxFileAcl read(Path source) throws IOException {
        return read(source, SYSTEM);
    }

    static LinuxFileAcl read(Path source, Access access) throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))
            || source.getFileSystem() != FileSystems.getDefault()) {
            return null;
        }
        byte[] path = nativePath(source);
        byte[] acl = attribute(path, ATTRIBUTE, access);
        byte[] defaults = Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) ? attribute(path, DEFAULT_ATTRIBUTE, access) : null;
        return new LinuxFileAcl(acl, defaults, Set.copyOf(Files.getPosixFilePermissions(source)), access);
    }

    private static byte[] attribute(byte[] path, byte[] name, Access access) throws IOException {
        byte[] value = new byte[256];
        int count = access.get(path, name, value);
        if (count == -34) { value = new byte[MAX_ACL_BYTES]; count = access.get(path, name, value); }
        if (absent(count)) {
            return null;
        } else {
            requireSuccess("read", count);
            if (count == 0 || count > value.length) {
                throw new IOException("Cannot preserve Linux file ACL: invalid access ACL size");
            }
            return Arrays.copyOf(value, count);
        }
    }

    public void apply(Path staged) throws IOException {
        byte[] path = nativePath(staged);
        if (accessAcl != null) {
            // Set the entire ACL, including its exact mask, in one operation.
            requireSuccess("write", access.set(path, ATTRIBUTE, accessAcl));
        } else {
            // A temp inode can inherit named entries even when the original had
            // none. Remove them before chmod could activate their permissions.
            int result = access.remove(path, ATTRIBUTE);
            if (!absent(result)) requireSuccess("remove", result);
            LinuxFileAcl cleared = read(staged, access);
            if (cleared == null || cleared.accessAcl != null) {
                throw new IOException("Cannot preserve Linux file ACL: inherited ACL was not removed");
            }
            Files.setPosixFilePermissions(staged, permissions);
        }
        if (Files.isDirectory(staged, LinkOption.NOFOLLOW_LINKS)) {
            if (defaultAcl != null) requireSuccess("write default", access.set(path, DEFAULT_ATTRIBUTE, defaultAcl));
            else { int result = access.remove(path, DEFAULT_ATTRIBUTE); if (!absent(result)) requireSuccess("remove default", result); }
        } else if (defaultAcl != null) throw new IOException("Cannot preserve a directory default ACL on a file");
        verify(staged);
    }

    public void verify(Path staged) throws IOException {
        LinuxFileAcl copied = read(staged, access);
        if (copied == null || !Arrays.equals(accessAcl, copied.accessAcl) || !Arrays.equals(defaultAcl, copied.defaultAcl)
            || !permissions.equals(copied.permissions)) {
            throw new IOException("Cannot preserve Linux file ACL: staged ACL or permissions differ from the original");
        }
    }

    public String signature() {
        return (accessAcl == null ? "absent" : java.util.Base64.getEncoder().encodeToString(accessAcl)) + ":"
            + (defaultAcl == null ? "absent" : java.util.Base64.getEncoder().encodeToString(defaultAcl));
    }
    @Override public boolean equals(Object other) {
        return other instanceof LinuxFileAcl value && Arrays.equals(accessAcl,value.accessAcl)
            && Arrays.equals(defaultAcl,value.defaultAcl) && permissions.equals(value.permissions);
    }
    @Override public int hashCode() { return java.util.Objects.hash(Arrays.hashCode(accessAcl),Arrays.hashCode(defaultAcl),permissions); }

    /** Path.toUri percent-encodes the original Unix bytes, including invalid UTF-8. */
    static byte[] nativePath(Path path) throws IOException {
        String encoded = path.toAbsolutePath().toUri().getRawPath();
        byte[] bytes = new byte[encoded.length() + 1];
        int count = 0;
        for (int i = 0; i < encoded.length(); i++) {
            char current = encoded.charAt(i);
            int value = current;
            if (current == '%') {
                if (i + 2 >= encoded.length()) throw new IOException("Invalid native file URI");
                int high = Character.digit(encoded.charAt(++i), 16);
                int low = Character.digit(encoded.charAt(++i), 16);
                if (high < 0 || low < 0) throw new IOException("Invalid native file URI");
                value = (high << 4) | low;
            }
            if (value == 0 || value > 127 && current != '%') {
                throw new IOException("Invalid native file URI");
            }
            bytes[count++] = (byte) value;
        }
        return Arrays.copyOf(bytes, count + 1);
    }

    private static boolean absent(int result) {
        return result == -ENODATA || result == -EOPNOTSUPP;
    }

    private static void requireSuccess(String operation, int result) throws IOException {
        if (result < 0) {
            throw new IOException("Cannot preserve Linux file ACL: " + operation + " failed (errno " + -result + ")");
        }
    }

    interface Access {
        int get(byte[] path, byte[] name, byte[] value) throws IOException;
        int set(byte[] path, byte[] name, byte[] value) throws IOException;
        int remove(byte[] path, byte[] name) throws IOException;
    }
}
