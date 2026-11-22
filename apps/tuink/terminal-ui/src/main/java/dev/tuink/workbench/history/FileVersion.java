package dev.tuink.workbench.history;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.storage.ContentFingerprint;
import dev.tuink.editor.storage.DocumentFileMetadata;
import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** One history event. Event identity, byte identity and ancestry are separate. */
public record FileVersion(Key key, String label, Instant createdAt, ContentSource content,
                          Key previousSave, Key derivedFrom) {
    public enum Origin { LOCAL, GIT, CURRENT }
    public enum CompareMode {
        CURRENT("Diff to current"), PREVIOUS("Diff to previous");
        private final String label;
        CompareMode(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Key(Origin origin, String namespace, String value) {
        public Key { Objects.requireNonNull(origin); Objects.requireNonNull(namespace); Objects.requireNonNull(value); }
    }
    public record Content(ImmutableLineSource text, DocumentFileMetadata metadata, ContentFingerprint fingerprint) {
        public Content {
            Objects.requireNonNull(text); Objects.requireNonNull(metadata);
            if (text.lineCount() < 1 || !metadata.isCompatibleWithLineCount(text.lineCount()))
                throw new IllegalArgumentException("Invalid captured version");
        }
    }
    @FunctionalInterface public interface ContentSource {
        /** Detached worker access; implementations must return the captured version, never a live buffer. */
        Content read(BooleanSupplier cancelled) throws IOException;
        /** Revalidate external authority after a comparison has completed. */
        default void validate(BooleanSupplier cancelled) throws IOException {}
    }
    public FileVersion { Objects.requireNonNull(key); Objects.requireNonNull(label); Objects.requireNonNull(content); }
    public static FileVersion captured(Key key, String label, Instant time, Content content, Key previous, Key derived) {
        return new FileVersion(key, label, time, cancelled -> {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Comparison cancelled");
            return content;
        }, previous, derived);
    }
}
