package dev.tuink.files.jvm;

import dev.tuink.storage.jvm.LinuxFileAcl;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** Access policy is part of a directory publication's identity, independently of file bytes. */
public record FileAccessAttributes(Set<PosixFilePermission> permissions, UserPrincipal owner, GroupPrincipal group,
                         List<AclEntry> acl, DosFlags dos, Integer unixMode, LinuxFileAcl linuxAcl) {
    public record DosFlags(boolean readOnly, boolean hidden, boolean system, boolean archive) {}
    public FileAccessAttributes {
        permissions = permissions == null ? null : Set.copyOf(permissions);
        acl = acl == null ? null : List.copyOf(acl);
    }
    public static FileAccessAttributes read(Path path) throws IOException {
        var physical = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!physical.isRegularFile() && !physical.isDirectory())
            throw new IOException("Access policies require an ordinary file or physical directory");
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        var attrs = posix == null ? null : posix.readAttributes();
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        var dos = attrs == null ? Files.getFileAttributeView(path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS) : null;
        var flags = dos == null ? null : dos.readAttributes();
        Integer unixMode = path.getFileSystem().supportedFileAttributeViews().contains("unix")
            ? (Integer) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS) & 07777 : null;
        return new FileAccessAttributes(attrs == null ? null : attrs.permissions(),
            attrs != null ? attrs.owner() : acl == null ? null : acl.getOwner(), attrs == null ? null : attrs.group(),
            acl == null ? null : acl.getAcl(), flags == null ? null
                : new DosFlags(flags.isReadOnly(), flags.isHidden(), flags.isSystem(), flags.isArchive()), unixMode,
            attrs != null && acl == null ? LinuxFileAcl.read(path) : null);
    }
    public void apply(Path path) throws IOException {
        var current = read(path);
        if (permissions != null) {
            var view = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("Destination cannot preserve POSIX access permissions");
            if (!Objects.equals(owner, current.owner)) view.setOwner(owner);
            if (!Objects.equals(group, current.group)) view.setGroup(group);
            if (linuxAcl == null && (!permissions.equals(current.permissions) || !Objects.equals(owner,current.owner) || !Objects.equals(group,current.group)))
                view.setPermissions(permissions);
        }
        if (acl != null) {
            var view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("Destination cannot preserve access control entries");
            if (!Objects.equals(owner, current.owner)) view.setOwner(owner);
            view.setAcl(acl);
        }
        if (dos != null) {
            var view = Files.getFileAttributeView(path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("Destination cannot preserve DOS access attributes");
            view.setHidden(dos.hidden); view.setSystem(dos.system); view.setArchive(dos.archive); view.setReadOnly(dos.readOnly);
        }
        if (linuxAcl != null) linuxAcl.apply(path);
        if (unixMode != null) Files.setAttribute(path, "unix:mode", unixMode, LinkOption.NOFOLLOW_LINKS);
        if (!equals(read(path))) throw new IOException("Published access attributes differ from the captured policy");
    }
    public String signature() {
        return (permissions == null ? "" : permissions.stream().map(Enum::name).sorted().toList()) + "|"
            + (owner == null ? "" : owner.getName()) + "|" + (group == null ? "" : group.getName()) + "|"
            + (acl == null ? "" : acl.stream().map(entry -> entry.type() + ":" + entry.principal().getName() + ":"
                + entry.permissions().stream().map(Enum::name).sorted().toList() + ":"
                + entry.flags().stream().map(Enum::name).sorted().toList()).toList()) + "|" + dos + "|" + unixMode
            + "|" + (linuxAcl == null ? "" : linuxAcl.signature());
    }
    public static void createPrivateDirectory(Path path) throws IOException {
        if (Files.getFileStore(path.getParent()).supportsFileAttributeView("posix"))
            Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        else Files.createDirectory(path);
    }
    public static void copyDirectory(Path source, Path target) throws IOException {
        // Let the provider retain extended/default ACLs and other copyable attributes as well.
        Files.copy(source, target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
        var posix = Files.getFileAttributeView(target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posix != null) posix.setPermissions(PosixFilePermissions.fromString("rwx------"));
    }
}
