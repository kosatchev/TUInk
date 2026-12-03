package dev.tuink.workbench.jvm.notes;

import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.workbench.platform.ResourceOpener;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.UnaryOperator;

/** Shared attachment guards and source-link construction; opening is supplied by the host. */
public final class NotesFileWorkflow {
    private NotesFileWorkflow() {}
    public static Path openAttachment(VaultConfiguration config, String name, ResourceOpener opener) throws IOException {
        Path path = attachment(config, name);
        if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("Attachment file is missing");
        opener.open(path.toUri());
        return path;
    }
    public static Path attachment(VaultConfiguration config, String name) throws IOException {
        Path path = attachmentPath(config, name);
        for (Path at = config.root(); !at.equals(path);) {
            Path suffix = at.relativize(path); if (suffix.getNameCount() == 0) break; at = at.resolve(suffix.getName(0));
            if (Files.isSymbolicLink(at)) throw new IOException("Attachment symlinks are not supported");
        }
        return path;
    }
    public static Path attachmentPath(VaultConfiguration config, String name) throws IOException {
        Path relative;
        try { relative = Path.of(name); } catch (IllegalArgumentException invalid) { throw new IOException("Invalid attachment name"); }
        if (name.isBlank() || relative.isAbsolute() || relative.normalize().startsWith("..") || name.indexOf('\\') >= 0
            || name.indexOf(':') >= 0) throw new IOException("Attachment is outside this folder");
        Path path = config.attachmentsRoot().resolve(relative).normalize();
        if (!path.startsWith(config.attachmentsRoot()) || path.equals(config.attachmentsRoot())) throw new IOException("Attachment is outside this folder");
        return path;
    }
    public static String link(Path note, Path target, String name, UnaryOperator<String> labelText) {
        String relative = note.getParent().relativize(target).toString().replace('\\', '/');
        String destination = java.net.URLEncoder.encode(relative, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20").replace("%2F", "/");
        String label = labelText.apply(name).replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
        String extension = name.toLowerCase(java.util.Locale.ROOT);
        String link = (extension.matches(".*\\.(png|jpg|jpeg|gif|webp|svg|bmp)$") ? "!" : "") + "[" + label + "](" + destination + ")";
        return link;
    }
}
