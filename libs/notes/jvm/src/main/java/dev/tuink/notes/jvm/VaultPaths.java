package dev.tuink.notes.jvm;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

/** Host path checks shared by the detached vault operations. No links are traversed inside a vault. */
final class VaultPaths {
    private VaultPaths() {}

    static Path root(Path value) throws IOException {
        Path root = value.toAbsolutePath().normalize();
        var attributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || !root.toRealPath().equals(root))
            throw new IOException("The notes folder must be an existing directory without symbolic links: " + root);
        return root;
    }

    static Path checked(Path root, Path value, boolean missingAllowed) throws IOException {
        root = root(root);
        Path path = value.isAbsolute() ? value.normalize() : root.resolve(value).normalize();
        if (!path.startsWith(root)) throw new IOException("Path escapes the notes folder: " + value);
        Path current = root;
        for (Path component : root.relativize(path)) {
            current = current.resolve(component);
            BasicFileAttributes attributes;
            try { attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
            catch (NoSuchFileException missing) {
                if (missingAllowed) return path;
                throw missing;
            }
            if (attributes.isSymbolicLink() || !attributes.isDirectory() && !current.equals(path))
                throw new IOException("A notes path contains a symbolic link or a non-directory: " + current);
            if (!attributes.isDirectory() && !attributes.isRegularFile())
                throw new IOException("A notes path is not a regular file or directory: " + current);
        }
        return path;
    }

    static void directory(Path root, Path directory, boolean create) throws IOException {
        checked(root, directory, create);
        Path current = root(root);
        for (Path component : current.relativize(directory)) {
            current = current.resolve(component);
            if (create) {
                try { Files.createDirectory(current); }
                catch (java.nio.file.FileAlreadyExistsException exists) { /* Validate the existing component below. */ }
            }
            var attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink())
                throw new IOException("A notes directory is not a regular directory: " + current);
        }
    }

    static boolean same(BasicFileAttributes first, BasicFileAttributes second) {
        return first.isRegularFile() == second.isRegularFile() && first.isDirectory() == second.isDirectory()
            && first.isSymbolicLink() == second.isSymbolicLink() && first.size() == second.size()
            && first.lastModifiedTime().equals(second.lastModifiedTime())
            && Objects.equals(first.fileKey(), second.fileKey());
    }
}
