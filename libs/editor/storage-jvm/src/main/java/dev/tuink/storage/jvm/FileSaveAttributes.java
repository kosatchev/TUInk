package dev.tuink.storage.jvm;

import dev.tuink.files.jvm.FileAccessAttributes;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.LinkedHashMap;
import java.util.Map;

/** Document-specific user attributes wrap the shared, verified filesystem access policy. */
final class FileSaveAttributes {
    private final FileAccessAttributes access;
    private final Map<String, byte[]> userAttributes;

    private FileSaveAttributes(FileAccessAttributes access, Map<String, byte[]> userAttributes) {
        this.access = access; this.userAttributes = userAttributes;
    }

    static FileSaveAttributes read(Path source) throws IOException {
        var access = FileAccessAttributes.read(source);
        Map<String, byte[]> userAttributes = new LinkedHashMap<>();
        var userView = Files.getFileAttributeView(source, UserDefinedFileAttributeView.class);
        if (userView != null) {
            for (String name : userView.list()) {
                ByteBuffer value = ByteBuffer.allocate(userView.size(name));
                userView.read(name, value); value.flip();
                byte[] bytes = new byte[value.remaining()]; value.get(bytes); userAttributes.put(name, bytes);
            }
        }
        return new FileSaveAttributes(access, userAttributes);
    }

    void apply(Path staged) throws IOException {
        try {
            if (!userAttributes.isEmpty()) {
                var view = Files.getFileAttributeView(staged, UserDefinedFileAttributeView.class);
                if (view == null) throw new IOException("User-defined file attributes are unavailable");
                for (var entry : userAttributes.entrySet()) {
                    ByteBuffer value = ByteBuffer.wrap(entry.getValue());
                    int written = view.write(entry.getKey(), value);
                    if (written != entry.getValue().length || value.hasRemaining())
                        throw new IOException("Incomplete extended attribute: " + entry.getKey());
                }
            }
            // Owner changes, ACL restoration and Unix special bits have one implementation.
            access.apply(staged);
        } catch (IOException | UnsupportedOperationException failure) {
            throw new IOException("Cannot preserve file attributes; original file was left unchanged", failure);
        }
    }
}
