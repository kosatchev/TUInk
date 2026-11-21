package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

/** Native filesystem adaptation for Git's byte paths; display strings never establish identity. */
public final class GitPaths {
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private GitPaths() {}

    /** A historical Git name need not be representable in the current host filesystem. */
    public static Optional<Path> resolveIfSupported(Path root, GitPath name) {
        if (File.separatorChar != '/' && name.utf8().isEmpty()) return Optional.empty();
        return Optional.of(resolve(root, name));
    }

    public static Path resolve(Path root, GitPath name) {
        Path base = root.toAbsolutePath();
        var decoded = name.utf8();
        Path result;
        if (decoded.isPresent()) result = base.resolve(decoded.get()).normalize();
        else {
            if (File.separatorChar != '/')
                throw new IllegalArgumentException("This filesystem cannot represent a non-UTF-8 Git path");
            var uri = new StringBuilder(directoryUri(base));
            for (byte value : name.bytes()) {
                int unsigned = Byte.toUnsignedInt(value);
                if (unsigned == '/') uri.append('/');
                else uri.append('%').append(HEX[unsigned >>> 4]).append(HEX[unsigned & 15]);
            }
            result = Path.of(URI.create(uri.toString())).normalize();
        }
        if (!result.startsWith(base) || result.equals(base))
            throw new IllegalArgumentException("Git path is outside its worktree");
        return result;
    }

    public static GitPath relative(Path root, Path file) {
        Path base = root.toAbsolutePath(), target = file.toAbsolutePath();
        if (!target.startsWith(base) || target.equals(base))
            throw new IllegalArgumentException("Git path must name a worktree descendant");
        String prefix = directoryUri(base), uri = target.toUri().toASCIIString();
        if (!uri.startsWith(prefix)) throw new IllegalArgumentException("Git path is outside its worktree");
        String encoded = uri.substring(prefix.length());
        if (encoded.endsWith("/")) encoded = encoded.substring(0, encoded.length() - 1);
        var bytes = new ByteArrayOutputStream(encoded.length());
        for (int at = 0; at < encoded.length(); at++) {
            char value = encoded.charAt(at);
            if (value == '%') {
                bytes.write(Integer.parseInt(encoded.substring(at + 1, at + 3), 16));
                at += 2;
            } else bytes.write(value);
        }
        return new GitPath(bytes.toByteArray());
    }

    private static String directoryUri(Path path) {
        String uri = path.toUri().toASCIIString();
        return uri.endsWith("/") ? uri : uri + "/";
    }
}
